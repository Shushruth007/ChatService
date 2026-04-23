data "http" "my_ip" {
  url = "https://checkip.amazonaws.com"
}

data "aws_ami" "al2023" {
  most_recent = true
  owners      = ["amazon"]
  filter {
    name   = "name"
    values = ["al2023-ami-*-x86_64"]
  }
}

locals {
  my_ip_cidr = "${chomp(data.http.my_ip.response_body)}/32"
}

resource "tls_private_key" "key" {
  algorithm = "RSA"
  rsa_bits  = 4096
}

resource "aws_key_pair" "key" {
  key_name   = "cs6650-assignment3-v3-key"
  public_key = tls_private_key.key.public_key_openssh
}

resource "local_sensitive_file" "pem" {
  content         = tls_private_key.key.private_key_pem
  filename        = "${path.module}/cs6650-assignment3-v3-key.pem"
  file_permission = "0400"
}

resource "aws_security_group" "sg" {
  name        = "cs6650-assignment3-v3-sg"
  description = "CS6650 assignment3 v3"
  vpc_id      = data.aws_vpc.default.id

  ingress {
    description = "SSH access"
    from_port   = 22
    to_port     = 22
    protocol    = "tcp"
    cidr_blocks = [local.my_ip_cidr]
  }

  ingress {
    description = "Tomcat access"
    from_port   = 8080
    to_port     = 8080
    protocol    = "tcp"
    cidr_blocks = [local.my_ip_cidr]
  }

  ingress {
    description     = "ALB to Tomcat"
    from_port       = 8080
    to_port         = 8080
    protocol        = "tcp"
    security_groups = [aws_security_group.alb_sg.id]
  }

  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }

  tags = { Name = "cs6650-assignment3-v3-sg", ManagedBy = "Terraform" }
}

data "aws_iam_instance_profile" "lab" {
  name = "LabInstanceProfile"
}

resource "aws_instance" "server1" {
  ami                    = data.aws_ami.al2023.id
  instance_type          = "t3.small"
  key_name               = aws_key_pair.key.key_name
  vpc_security_group_ids = [aws_security_group.sg.id]
  iam_instance_profile   = data.aws_iam_instance_profile.lab.name

  user_data = <<-EOF
    #!/bin/bash
    sudo yum update -y
    sudo yum install -y java-21-amazon-corretto-headless wget

    cd /opt
    sudo wget -q https://archive.apache.org/dist/tomcat/tomcat-9/v9.0.65/bin/apache-tomcat-9.0.65.tar.gz
    sudo tar -xzf apache-tomcat-9.0.65.tar.gz
    sudo mv apache-tomcat-9.0.65 tomcat9
    sudo chown -R ec2-user:ec2-user /opt/tomcat9
    sudo chmod +x /opt/tomcat9/bin/*.sh

    sudo cat > /opt/tomcat9/conf/tomcat-users.xml << 'XMLEOF'
    <?xml version="1.0" encoding="UTF-8"?>
    <tomcat-users xmlns="http://tomcat.apache.org/xml"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                  xsi:schemaLocation="http://tomcat.apache.org/xml tomcat-users.xsd"
                  version="1.0">
      <role rolename="manager-gui"/>
      <role rolename="manager-script"/>
      <role rolename="admin-gui"/>
      <user username="admin" password="admin123" roles="manager-gui,manager-script,admin-gui"/>
    </tomcat-users>
    XMLEOF

    sudo sed -i 's/allow="127\\.\\d+\\.\\d+\\.\\d+|::1|0:0:0:0:0:0:0:1"/allow=".*"/g' \
      /opt/tomcat9/webapps/manager/META-INF/context.xml

    aws s3 cp s3://${aws_s3_bucket.war_files.bucket}/ChatServer-v3/ChatServer-v3-1.0-SNAPSHOT.war \
      /opt/tomcat9/webapps/ChatServer-v3.war

    echo 'export CATALINA_OPTS="-Xms512m -Xmx1280m"' | sudo tee /opt/tomcat9/bin/setenv.sh
    sudo chmod +x /opt/tomcat9/bin/setenv.sh

    echo "BROADCAST_QUEUE_URL=${aws_sqs_queue.chat_broadcast_queue_1.url}" >> /etc/environment
    echo "SNS_TOPIC_ARN=${aws_sns_topic.chat_topic.arn}" >> /etc/environment
    echo "SERVER_ID=server-1" >> /etc/environment
    echo "DB_URL=jdbc:postgresql://${aws_db_instance.postgres.address}:5432/cs6650db?ssl=true&sslmode=verify-full&sslrootcert=/etc/pki/ca-trust/source/anchors/rds-global-bundle.pem" >> /etc/environment
    echo "DB_USER=${aws_db_instance.postgres.username}" >> /etc/environment
    echo "DB_PASS=${random_password.db_password.result}" >> /etc/environment

    curl -sS https://truststore.pki.rds.amazonaws.com/global/global-bundle.pem \
      -o /etc/pki/ca-trust/source/anchors/rds-global-bundle.pem
    update-ca-trust

    cat > /etc/systemd/system/tomcat.service << 'SVCEOF'
    [Unit]
    Description=Apache Tomcat 9
    After=network.target

    [Service]
    Type=forking
    User=ec2-user
    Environment=JAVA_HOME=/usr/lib/jvm/java-21-amazon-corretto
    Environment=CATALINA_HOME=/opt/tomcat9
    Environment=CATALINA_OPTS=-Xms512m -Xmx1280m
    EnvironmentFile=/etc/environment
    ExecStart=/opt/tomcat9/bin/startup.sh
    ExecStop=/opt/tomcat9/bin/shutdown.sh
    Restart=on-failure
    RestartSec=10

    [Install]
    WantedBy=multi-user.target
    SVCEOF

    sudo systemctl daemon-reload
    sudo systemctl enable tomcat
    sudo systemctl start tomcat
  EOF

  tags = { Name = "cs6650-server1-v3", Environment = "Development", ManagedBy = "Terraform" }
}

resource "aws_instance" "server2" {
  count                  = var.server_count >= 2 ? 1 : 0
  ami                    = data.aws_ami.al2023.id
  instance_type          = "t3.small"
  key_name               = aws_key_pair.key.key_name
  vpc_security_group_ids = [aws_security_group.sg.id]
  iam_instance_profile   = data.aws_iam_instance_profile.lab.name

  user_data = <<-EOF
    #!/bin/bash
    sudo yum update -y
    sudo yum install -y java-21-amazon-corretto-headless wget

    cd /opt
    sudo wget -q https://archive.apache.org/dist/tomcat/tomcat-9/v9.0.65/bin/apache-tomcat-9.0.65.tar.gz
    sudo tar -xzf apache-tomcat-9.0.65.tar.gz
    sudo mv apache-tomcat-9.0.65 tomcat9
    sudo chown -R ec2-user:ec2-user /opt/tomcat9
    sudo chmod +x /opt/tomcat9/bin/*.sh

    sudo cat > /opt/tomcat9/conf/tomcat-users.xml << 'XMLEOF'
    <?xml version="1.0" encoding="UTF-8"?>
    <tomcat-users xmlns="http://tomcat.apache.org/xml"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                  xsi:schemaLocation="http://tomcat.apache.org/xml tomcat-users.xsd"
                  version="1.0">
      <role rolename="manager-gui"/>
      <role rolename="manager-script"/>
      <role rolename="admin-gui"/>
      <user username="admin" password="admin123" roles="manager-gui,manager-script,admin-gui"/>
    </tomcat-users>
    XMLEOF

    sudo sed -i 's/allow="127\\.\\d+\\.\\d+\\.\\d+|::1|0:0:0:0:0:0:0:1"/allow=".*"/g' \
      /opt/tomcat9/webapps/manager/META-INF/context.xml

    aws s3 cp s3://${aws_s3_bucket.war_files.bucket}/ChatServer-v3/ChatServer-v3-1.0-SNAPSHOT.war \
      /opt/tomcat9/webapps/ChatServer-v3.war

    echo 'export CATALINA_OPTS="-Xms512m -Xmx1280m"' | sudo tee /opt/tomcat9/bin/setenv.sh
    sudo chmod +x /opt/tomcat9/bin/setenv.sh

    echo "BROADCAST_QUEUE_URL=${aws_sqs_queue.chat_broadcast_queue_2.url}" >> /etc/environment
    echo "SNS_TOPIC_ARN=${aws_sns_topic.chat_topic.arn}" >> /etc/environment
    echo "SERVER_ID=server-2" >> /etc/environment
    echo "DB_URL=jdbc:postgresql://${aws_db_instance.postgres.address}:5432/cs6650db?ssl=true&sslmode=verify-full&sslrootcert=/etc/pki/ca-trust/source/anchors/rds-global-bundle.pem" >> /etc/environment
    echo "DB_USER=${aws_db_instance.postgres.username}" >> /etc/environment
    echo "DB_PASS=${random_password.db_password.result}" >> /etc/environment

    curl -sS https://truststore.pki.rds.amazonaws.com/global/global-bundle.pem \
      -o /etc/pki/ca-trust/source/anchors/rds-global-bundle.pem
    update-ca-trust

    cat > /etc/systemd/system/tomcat.service << 'SVCEOF'
    [Unit]
    Description=Apache Tomcat 9
    After=network.target

    [Service]
    Type=forking
    User=ec2-user
    Environment=JAVA_HOME=/usr/lib/jvm/java-21-amazon-corretto
    Environment=CATALINA_HOME=/opt/tomcat9
    Environment=CATALINA_OPTS=-Xms512m -Xmx1280m
    EnvironmentFile=/etc/environment
    ExecStart=/opt/tomcat9/bin/startup.sh
    ExecStop=/opt/tomcat9/bin/shutdown.sh
    Restart=on-failure
    RestartSec=10

    [Install]
    WantedBy=multi-user.target
    SVCEOF

    sudo systemctl daemon-reload
    sudo systemctl enable tomcat
    sudo systemctl start tomcat
  EOF

  tags = { Name = "cs6650-server2-v3", Environment = "Development", ManagedBy = "Terraform" }
}

resource "aws_instance" "server3" {
  count                  = var.server_count >= 3 ? 1 : 0
  ami                    = data.aws_ami.al2023.id
  instance_type          = "t3.small"
  key_name               = aws_key_pair.key.key_name
  vpc_security_group_ids = [aws_security_group.sg.id]
  iam_instance_profile   = data.aws_iam_instance_profile.lab.name

  user_data = <<-EOF
    #!/bin/bash
    sudo yum update -y
    sudo yum install -y java-21-amazon-corretto-headless wget

    cd /opt
    sudo wget -q https://archive.apache.org/dist/tomcat/tomcat-9/v9.0.65/bin/apache-tomcat-9.0.65.tar.gz
    sudo tar -xzf apache-tomcat-9.0.65.tar.gz
    sudo mv apache-tomcat-9.0.65 tomcat9
    sudo chown -R ec2-user:ec2-user /opt/tomcat9
    sudo chmod +x /opt/tomcat9/bin/*.sh

    sudo cat > /opt/tomcat9/conf/tomcat-users.xml << 'XMLEOF'
    <?xml version="1.0" encoding="UTF-8"?>
    <tomcat-users xmlns="http://tomcat.apache.org/xml"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                  xsi:schemaLocation="http://tomcat.apache.org/xml tomcat-users.xsd"
                  version="1.0">
      <role rolename="manager-gui"/>
      <role rolename="manager-script"/>
      <role rolename="admin-gui"/>
      <user username="admin" password="admin123" roles="manager-gui,manager-script,admin-gui"/>
    </tomcat-users>
    XMLEOF

    sudo sed -i 's/allow="127\\.\\d+\\.\\d+\\.\\d+|::1|0:0:0:0:0:0:0:1"/allow=".*"/g' \
      /opt/tomcat9/webapps/manager/META-INF/context.xml

    aws s3 cp s3://${aws_s3_bucket.war_files.bucket}/ChatServer-v3/ChatServer-v3-1.0-SNAPSHOT.war \
      /opt/tomcat9/webapps/ChatServer-v3.war

    echo 'export CATALINA_OPTS="-Xms512m -Xmx1280m"' | sudo tee /opt/tomcat9/bin/setenv.sh
    sudo chmod +x /opt/tomcat9/bin/setenv.sh

    echo "BROADCAST_QUEUE_URL=${aws_sqs_queue.chat_broadcast_queue_3[0].url}" >> /etc/environment
    echo "SNS_TOPIC_ARN=${aws_sns_topic.chat_topic.arn}" >> /etc/environment
    echo "SERVER_ID=server-3" >> /etc/environment
    echo "DB_URL=jdbc:postgresql://${aws_db_instance.postgres.address}:5432/cs6650db?ssl=true&sslmode=verify-full&sslrootcert=/etc/pki/ca-trust/source/anchors/rds-global-bundle.pem" >> /etc/environment
    echo "DB_USER=${aws_db_instance.postgres.username}" >> /etc/environment
    echo "DB_PASS=${random_password.db_password.result}" >> /etc/environment

    curl -sS https://truststore.pki.rds.amazonaws.com/global/global-bundle.pem \
      -o /etc/pki/ca-trust/source/anchors/rds-global-bundle.pem
    update-ca-trust

    cat > /etc/systemd/system/tomcat.service << 'SVCEOF'
    [Unit]
    Description=Apache Tomcat 9
    After=network.target

    [Service]
    Type=forking
    User=ec2-user
    Environment=JAVA_HOME=/usr/lib/jvm/java-21-amazon-corretto
    Environment=CATALINA_HOME=/opt/tomcat9
    Environment=CATALINA_OPTS=-Xms512m -Xmx1280m
    EnvironmentFile=/etc/environment
    ExecStart=/opt/tomcat9/bin/startup.sh
    ExecStop=/opt/tomcat9/bin/shutdown.sh
    Restart=on-failure
    RestartSec=10

    [Install]
    WantedBy=multi-user.target
    SVCEOF

    sudo systemctl daemon-reload
    sudo systemctl enable tomcat
    sudo systemctl start tomcat
  EOF

  tags = { Name = "cs6650-server3-v3", Environment = "Development", ManagedBy = "Terraform" }
}

resource "aws_instance" "server4" {
  count                  = var.server_count >= 4 ? 1 : 0
  ami                    = data.aws_ami.al2023.id
  instance_type          = "t3.small"
  key_name               = aws_key_pair.key.key_name
  vpc_security_group_ids = [aws_security_group.sg.id]
  iam_instance_profile   = data.aws_iam_instance_profile.lab.name

  user_data = <<-EOF
    #!/bin/bash
    sudo yum update -y
    sudo yum install -y java-21-amazon-corretto-headless wget

    cd /opt
    sudo wget -q https://archive.apache.org/dist/tomcat/tomcat-9/v9.0.65/bin/apache-tomcat-9.0.65.tar.gz
    sudo tar -xzf apache-tomcat-9.0.65.tar.gz
    sudo mv apache-tomcat-9.0.65 tomcat9
    sudo chown -R ec2-user:ec2-user /opt/tomcat9
    sudo chmod +x /opt/tomcat9/bin/*.sh

    sudo cat > /opt/tomcat9/conf/tomcat-users.xml << 'XMLEOF'
    <?xml version="1.0" encoding="UTF-8"?>
    <tomcat-users xmlns="http://tomcat.apache.org/xml"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                  xsi:schemaLocation="http://tomcat.apache.org/xml tomcat-users.xsd"
                  version="1.0">
      <role rolename="manager-gui"/>
      <role rolename="manager-script"/>
      <role rolename="admin-gui"/>
      <user username="admin" password="admin123" roles="manager-gui,manager-script,admin-gui"/>
    </tomcat-users>
    XMLEOF

    sudo sed -i 's/allow="127\\.\\d+\\.\\d+\\.\\d+|::1|0:0:0:0:0:0:0:1"/allow=".*"/g' \
      /opt/tomcat9/webapps/manager/META-INF/context.xml

    aws s3 cp s3://${aws_s3_bucket.war_files.bucket}/ChatServer-v3/ChatServer-v3-1.0-SNAPSHOT.war \
      /opt/tomcat9/webapps/ChatServer-v3.war

    echo 'export CATALINA_OPTS="-Xms512m -Xmx1280m"' | sudo tee /opt/tomcat9/bin/setenv.sh
    sudo chmod +x /opt/tomcat9/bin/setenv.sh

    echo "BROADCAST_QUEUE_URL=${aws_sqs_queue.chat_broadcast_queue_4[0].url}" >> /etc/environment
    echo "SNS_TOPIC_ARN=${aws_sns_topic.chat_topic.arn}" >> /etc/environment
    echo "SERVER_ID=server-4" >> /etc/environment
    echo "DB_URL=jdbc:postgresql://${aws_db_instance.postgres.address}:5432/cs6650db?ssl=true&sslmode=verify-full&sslrootcert=/etc/pki/ca-trust/source/anchors/rds-global-bundle.pem" >> /etc/environment
    echo "DB_USER=${aws_db_instance.postgres.username}" >> /etc/environment
    echo "DB_PASS=${random_password.db_password.result}" >> /etc/environment

    curl -sS https://truststore.pki.rds.amazonaws.com/global/global-bundle.pem \
      -o /etc/pki/ca-trust/source/anchors/rds-global-bundle.pem
    update-ca-trust

    cat > /etc/systemd/system/tomcat.service << 'SVCEOF'
    [Unit]
    Description=Apache Tomcat 9
    After=network.target

    [Service]
    Type=forking
    User=ec2-user
    Environment=JAVA_HOME=/usr/lib/jvm/java-21-amazon-corretto
    Environment=CATALINA_HOME=/opt/tomcat9
    Environment=CATALINA_OPTS=-Xms512m -Xmx1280m
    EnvironmentFile=/etc/environment
    ExecStart=/opt/tomcat9/bin/startup.sh
    ExecStop=/opt/tomcat9/bin/shutdown.sh
    Restart=on-failure
    RestartSec=10

    [Install]
    WantedBy=multi-user.target
    SVCEOF

    sudo systemctl daemon-reload
    sudo systemctl enable tomcat
    sudo systemctl start tomcat
  EOF

  tags = { Name = "cs6650-server4-v3", Environment = "Development", ManagedBy = "Terraform" }
}

resource "aws_instance" "consumer" {
  ami                    = data.aws_ami.al2023.id
  instance_type          = "t3.small"
  key_name               = aws_key_pair.key.key_name
  vpc_security_group_ids = [aws_security_group.sg.id]
  iam_instance_profile   = data.aws_iam_instance_profile.lab.name

  user_data = <<-EOF
    #!/bin/bash
    sudo yum update -y
    sudo yum install -y java-21-amazon-corretto-headless

    mkdir -p /opt/consumer

    aws s3 cp s3://${aws_s3_bucket.war_files.bucket}/Consumer-v2/Consumer-v2-1.0-SNAPSHOT.jar \
      /opt/consumer/Consumer.jar

    curl -sS https://truststore.pki.rds.amazonaws.com/global/global-bundle.pem \
      -o /opt/consumer/global-bundle.pem

    echo "CONSUMER_QUEUE_URL=${aws_sqs_queue.consumer_queue.url}" >> /etc/environment
    echo "DB_URL=jdbc:postgresql://${aws_db_instance.postgres.address}:5432/cs6650db?ssl=true&sslmode=verify-full&sslrootcert=/opt/consumer/global-bundle.pem" >> /etc/environment
    echo "DB_USER=${aws_db_instance.postgres.username}" >> /etc/environment
    echo "DB_PASS=${random_password.db_password.result}" >> /etc/environment

    cat > /etc/systemd/system/consumer.service << 'SVCEOF'
    [Unit]
    Description=CS6650 Consumer v2
    After=network.target

    [Service]
    Type=simple
    User=ec2-user
    EnvironmentFile=/etc/environment
    ExecStart=/usr/bin/java -jar /opt/consumer/Consumer.jar
    Restart=on-failure
    RestartSec=10

    [Install]
    WantedBy=multi-user.target
    SVCEOF

    sudo systemctl daemon-reload
    sudo systemctl enable consumer
    sudo systemctl start consumer
  EOF

  tags = { Name = "cs6650-consumer-v2", Environment = "Development", ManagedBy = "Terraform" }
}

resource "aws_instance" "consumer2" {
  count                  = var.consumer_count >= 2 ? 1 : 0
  ami                    = data.aws_ami.al2023.id
  instance_type          = "t3.small"
  key_name               = aws_key_pair.key.key_name
  vpc_security_group_ids = [aws_security_group.sg.id]
  iam_instance_profile   = data.aws_iam_instance_profile.lab.name

  user_data = <<-EOF
    #!/bin/bash
    sudo yum update -y
    sudo yum install -y java-21-amazon-corretto-headless

    mkdir -p /opt/consumer

    aws s3 cp s3://${aws_s3_bucket.war_files.bucket}/Consumer-v2/Consumer-v2-1.0-SNAPSHOT.jar \
      /opt/consumer/Consumer.jar

    curl -sS https://truststore.pki.rds.amazonaws.com/global/global-bundle.pem \
      -o /opt/consumer/global-bundle.pem

    echo "CONSUMER_QUEUE_URL=${aws_sqs_queue.consumer_queue.url}" >> /etc/environment
    echo "DB_URL=jdbc:postgresql://${aws_db_instance.postgres.address}:5432/cs6650db?ssl=true&sslmode=verify-full&sslrootcert=/opt/consumer/global-bundle.pem" >> /etc/environment
    echo "DB_USER=${aws_db_instance.postgres.username}" >> /etc/environment
    echo "DB_PASS=${random_password.db_password.result}" >> /etc/environment

    cat > /etc/systemd/system/consumer.service << 'SVCEOF'
    [Unit]
    Description=CS6650 Consumer v2 (instance 2)
    After=network.target

    [Service]
    Type=simple
    User=ec2-user
    EnvironmentFile=/etc/environment
    ExecStart=/usr/bin/java -jar /opt/consumer/Consumer.jar
    Restart=on-failure
    RestartSec=10

    [Install]
    WantedBy=multi-user.target
    SVCEOF

    sudo systemctl daemon-reload
    sudo systemctl enable consumer
    sudo systemctl start consumer
  EOF

  tags = { Name = "cs6650-consumer2-v2", Environment = "Development", ManagedBy = "Terraform" }
}

output "server1_public_ip" {
  value = aws_instance.server1.public_ip
}

output "server1_ssh_command" {
  value = "ssh -i cs6650-assignment3-v3-key.pem ec2-user@${aws_instance.server1.public_ip}"
}

output "server2_public_ip" {
  value = var.server_count >= 2 ? aws_instance.server2[0].public_ip : "N/A"
}

output "server2_ssh_command" {
  value = var.server_count >= 2 ? "ssh -i cs6650-assignment3-v3-key.pem ec2-user@${aws_instance.server2[0].public_ip}" : "N/A"
}

output "server3_public_ip" {
  value = var.server_count >= 3 ? aws_instance.server3[0].public_ip : "N/A"
}

output "server3_ssh_command" {
  value = var.server_count >= 3 ? "ssh -i cs6650-assignment3-v3-key.pem ec2-user@${aws_instance.server3[0].public_ip}" : "N/A"
}

output "server4_public_ip" {
  value = var.server_count >= 4 ? aws_instance.server4[0].public_ip : "N/A"
}

output "server4_ssh_command" {
  value = var.server_count >= 4 ? "ssh -i cs6650-assignment3-v3-key.pem ec2-user@${aws_instance.server4[0].public_ip}" : "N/A"
}

output "consumer_public_ip" {
  value = aws_instance.consumer.public_ip
}

output "consumer_ssh_command" {
  value = "ssh -i cs6650-assignment3-v3-key.pem ec2-user@${aws_instance.consumer.public_ip}"
}

output "consumer2_public_ip" {
  value = var.consumer_count >= 2 ? aws_instance.consumer2[0].public_ip : "N/A"
}

output "consumer2_ssh_command" {
  value = var.consumer_count >= 2 ? "ssh -i cs6650-assignment3-v3-key.pem ec2-user@${aws_instance.consumer2[0].public_ip}" : "N/A"
}
