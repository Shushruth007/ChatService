provider "aws" {
  region = "us-east-1"
}

resource "aws_sqs_queue" "chat_message_queue" {

  name = "ChatMessageQueue.fifo"

  # Optional settings
  visibility_timeout_seconds = 30
  message_retention_seconds  = 345600   # 4 days
  delay_seconds              = 0
  receive_wait_time_seconds  = 0
  fifo_queue                 = true

  # High throughput mode (up to 70,000 TPS)
  deduplication_scope   = "messageGroup"
  fifo_throughput_limit = "perMessageGroupId"

  tags = {
    Name        = "ChatMessageQueue"
    Environment = "Development"
    ManagedBy   = "Terraform"
  }
}

resource "aws_sqs_queue" "chat_broadcast_queue" {

  name = "ChatBroadcastQueue.fifo"

  # Optional settings
  visibility_timeout_seconds = 30
  message_retention_seconds  = 345600   # 4 days
  delay_seconds              = 0
  receive_wait_time_seconds  = 0
  fifo_queue = true

  # High throughput mode (up to 70,000 TPS)
  deduplication_scope   = "messageGroup"
  fifo_throughput_limit = "perMessageGroupId"

  tags = {
    Name        = "ChatBroadcastQueue"
    Environment = "Development"
    ManagedBy   = "Terraform"
  }
}

resource "aws_sns_topic" "chat_topic" {

  name = "ChatMessageTopic.fifo"
  fifo_topic = true

  # High throughput mode
  fifo_throughput_scope = "MessageGroup"

  tags = {
    Name        = "ChatMessageTopic"
    Environment = "Development"
    ManagedBy   = "Terraform"
  }
}

resource "aws_sqs_queue_policy" "queue_policy_1" {
  queue_url = aws_sqs_queue.chat_broadcast_queue.id

  depends_on = [aws_sns_topic.chat_topic]

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect    = "Allow"
        Principal = {
          Service = "sns.amazonaws.com"
        }
        Action   = "sqs:SendMessage"
        Resource = aws_sqs_queue.chat_broadcast_queue.arn
        Condition = {
          ArnEquals = {
            "aws:SourceArn" = aws_sns_topic.chat_topic.arn
          }
        }
      }
    ]
  })
}

resource "aws_sns_topic_subscription" "subscription_server1" {
  topic_arn            = aws_sns_topic.chat_topic.arn
  protocol             = "sqs"
  endpoint             = aws_sqs_queue.chat_broadcast_queue.arn
  raw_message_delivery = true
}

resource "aws_sqs_queue" "chat_broadcast_queue_2" {
  name                       = "ChatBroadcastQueue2.fifo"
  visibility_timeout_seconds = 30
  message_retention_seconds  = 345600
  delay_seconds              = 0
  receive_wait_time_seconds  = 0
  fifo_queue                 = true
  deduplication_scope        = "messageGroup"
  fifo_throughput_limit      = "perMessageGroupId"

  tags = {
    Name        = "ChatBroadcastQueue2"
    Environment = "Development"
    ManagedBy   = "Terraform"
  }
}

resource "aws_sqs_queue_policy" "queue_policy_2" {
  queue_url = aws_sqs_queue.chat_broadcast_queue_2.id

  depends_on = [aws_sns_topic.chat_topic]

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect    = "Allow"
        Principal = { Service = "sns.amazonaws.com" }
        Action    = "sqs:SendMessage"
        Resource  = aws_sqs_queue.chat_broadcast_queue_2.arn
        Condition = {
          ArnEquals = {
            "aws:SourceArn" = aws_sns_topic.chat_topic.arn
          }
        }
      }
    ]
  })
}

resource "aws_sns_topic_subscription" "subscription_server2" {
  topic_arn            = aws_sns_topic.chat_topic.arn
  protocol             = "sqs"
  endpoint             = aws_sqs_queue.chat_broadcast_queue_2.arn
  raw_message_delivery = true
}
