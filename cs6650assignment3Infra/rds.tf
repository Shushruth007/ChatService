resource "random_password" "db_password" {
  length           = 16
  special          = true
  override_special = "!#$%&*()-_=+[]{}<>:?"
}

resource "aws_db_subnet_group" "postgres" {
  name       = "cs6650-postgres-subnet-group-v3"
  subnet_ids = data.aws_subnets.default.ids

  tags = {
    Name      = "cs6650-postgres-subnet-group-v3"
    ManagedBy = "Terraform"
  }
}

resource "aws_security_group" "rds_sg" {
  name        = "cs6650-rds-sg-v3"
  description = "Allow Postgres from EC2 instances"
  vpc_id      = data.aws_vpc.default.id

  ingress {
    description     = "Postgres from EC2 instances"
    from_port       = 5432
    to_port         = 5432
    protocol        = "tcp"
    security_groups = [aws_security_group.sg.id]
  }

  ingress {
    description = "Postgres from local machine"
    from_port   = 5432
    to_port     = 5432
    protocol    = "tcp"
    cidr_blocks = [local.my_ip_cidr]
  }

  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }

  tags = {
    Name      = "cs6650-rds-sg-v3"
    ManagedBy = "Terraform"
  }
}

resource "aws_db_instance" "postgres" {
  identifier        = "cs6650-postgres-v3"
  engine            = "postgres"
  engine_version    = "16"
  instance_class    = "db.t3.micro"
  allocated_storage = 20
  storage_type      = "gp2"

  db_name  = "cs6650db"
  username = "cs6650admin"
  password = random_password.db_password.result

  db_subnet_group_name   = aws_db_subnet_group.postgres.name
  vpc_security_group_ids = [aws_security_group.rds_sg.id]

  publicly_accessible = true
  multi_az            = false
  skip_final_snapshot = true
  deletion_protection = false

  tags = {
    Name      = "cs6650-postgres-v3"
    ManagedBy = "Terraform"
  }
}

output "db_endpoint" {
  value       = aws_db_instance.postgres.address
  description = "RDS Postgres hostname"
}

output "db_port" {
  value = aws_db_instance.postgres.port
}

output "db_name" {
  value = aws_db_instance.postgres.db_name
}

output "db_username" {
  value = aws_db_instance.postgres.username
}

output "db_password" {
  value     = random_password.db_password.result
  sensitive = true
}
