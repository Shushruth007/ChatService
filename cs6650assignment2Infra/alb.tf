data "aws_vpc" "default" {
  default = true
}

data "aws_subnets" "default" {
  filter {
    name   = "vpc-id"
    values = [data.aws_vpc.default.id]
  }
}

resource "aws_security_group" "alb_sg" {
  name        = "cs6650-alb-sg"
  description = "ALB security group"
  vpc_id      = data.aws_vpc.default.id

  ingress {
    description = "HTTP from my IP only"
    from_port   = 80
    to_port     = 80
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
    Name        = "cs6650-alb-sg"
    Environment = "Development"
    ManagedBy   = "Terraform"
  }
}

# Allow ALB to reach servers on Tomcat port
resource "aws_security_group_rule" "alb_to_servers" {
  type                     = "ingress"
  from_port                = 8080
  to_port                  = 8080
  protocol                 = "tcp"
  source_security_group_id = aws_security_group.alb_sg.id
  security_group_id        = aws_security_group.sg.id
  description              = "Allow ALB to reach Tomcat"

  depends_on = [
    aws_security_group.alb_sg,
    aws_security_group.sg,
  ]
}

resource "aws_lb" "chat_alb" {
  name               = "cs6650-chat-alb"
  internal           = false
  load_balancer_type = "application"
  security_groups    = [aws_security_group.alb_sg.id]
  subnets            = data.aws_subnets.default.ids

  tags = {
    Name        = "cs6650-chat-alb"
    Environment = "Development"
    ManagedBy   = "Terraform"
  }
}

resource "aws_lb_target_group" "chat_servers" {
  name     = "cs6650-chat-servers"
  port     = 8080
  protocol = "HTTP"
  vpc_id   = data.aws_vpc.default.id

  # Pin each client to the same server for the life of their session
  stickiness {
    type            = "lb_cookie"
    cookie_duration = 3600 # 1 hour
    enabled         = true
  }

  health_check {
    path                = "/ChatServer-v2/health"
    port                = "traffic-port"
    protocol            = "HTTP"
    matcher             = "200"
    interval            = 30
    timeout             = 5
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }

  tags = {
    Name        = "cs6650-chat-servers"
    Environment = "Development"
    ManagedBy   = "Terraform"
  }
}

resource "aws_lb_target_group_attachment" "server1" {
  target_group_arn = aws_lb_target_group.chat_servers.arn
  target_id        = aws_instance.server.id
  port             = 8080
}

resource "aws_lb_target_group_attachment" "server2" {
  target_group_arn = aws_lb_target_group.chat_servers.arn
  target_id        = aws_instance.server2.id
  port             = 8080
}

resource "aws_lb_listener" "http" {
  load_balancer_arn = aws_lb.chat_alb.arn
  port              = 80
  protocol          = "HTTP"

  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.chat_servers.arn
  }
}

output "alb_dns_name" {
  value       = aws_lb.chat_alb.dns_name
  description = "Point your client at this URL"
}
