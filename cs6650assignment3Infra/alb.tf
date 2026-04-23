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
  name        = "cs6650-alb-sg-v3"
  description = "ALB security group for assignment 3"
  vpc_id      = data.aws_vpc.default.id

  ingress {
    description = "HTTP"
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

  tags = { Name = "cs6650-alb-sg-v3", ManagedBy = "Terraform" }
}

resource "aws_lb" "chat_alb" {
  name               = "cs6650-chat-alb-v3"
  internal           = false
  load_balancer_type = "application"
  security_groups    = [aws_security_group.alb_sg.id]
  subnets            = data.aws_subnets.default.ids
  idle_timeout       = 3600

  tags = { Name = "cs6650-chat-alb-v3", ManagedBy = "Terraform" }
}

resource "aws_lb_target_group" "chat_servers" {
  name     = "cs6650-chat-servers-v3"
  port     = 8080
  protocol = "HTTP"
  vpc_id   = data.aws_vpc.default.id

  stickiness {
    type            = "lb_cookie"
    cookie_duration = 3600
    enabled         = true
  }

  health_check {
    path                = "/ChatServer-v3/health"
    port                = "traffic-port"
    protocol            = "HTTP"
    matcher             = "200"
    interval            = 30
    timeout             = 5
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }

  tags = { Name = "cs6650-chat-servers-v3", ManagedBy = "Terraform" }
}

resource "aws_lb_target_group_attachment" "server1" {
  target_group_arn = aws_lb_target_group.chat_servers.arn
  target_id        = aws_instance.server1.id
  port             = 8080
}

resource "aws_lb_target_group_attachment" "server2" {
  count            = var.server_count >= 2 ? 1 : 0
  target_group_arn = aws_lb_target_group.chat_servers.arn
  target_id        = aws_instance.server2[0].id
  port             = 8080
}

resource "aws_lb_target_group_attachment" "server3" {
  count            = var.server_count >= 3 ? 1 : 0
  target_group_arn = aws_lb_target_group.chat_servers.arn
  target_id        = aws_instance.server3[0].id
  port             = 8080
}

resource "aws_lb_target_group_attachment" "server4" {
  count            = var.server_count >= 4 ? 1 : 0
  target_group_arn = aws_lb_target_group.chat_servers.arn
  target_id        = aws_instance.server4[0].id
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
