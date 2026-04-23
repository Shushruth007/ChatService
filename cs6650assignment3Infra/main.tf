provider "aws" {
  region = "us-west-2"
}

# ── SQS queues ────────────────────────────────────────────────────────────────

resource "aws_sqs_queue" "chat_broadcast_queue_1" {
  name                       = "ChatBroadcastQueue-v3.fifo"
  visibility_timeout_seconds = 30
  message_retention_seconds  = 345600
  fifo_queue                 = true
  deduplication_scope        = "messageGroup"
  fifo_throughput_limit      = "perMessageGroupId"

  tags = { Name = "ChatBroadcastQueue-v3", ManagedBy = "Terraform" }
}

resource "aws_sqs_queue" "chat_broadcast_queue_2" {
  name                       = "ChatBroadcastQueue2-v3.fifo"
  visibility_timeout_seconds = 30
  message_retention_seconds  = 345600
  fifo_queue                 = true
  deduplication_scope        = "messageGroup"
  fifo_throughput_limit      = "perMessageGroupId"

  tags = { Name = "ChatBroadcastQueue2-v3", ManagedBy = "Terraform" }
}

resource "aws_sqs_queue" "consumer_queue" {
  name                       = "ConsumerQueue-v3.fifo"
  visibility_timeout_seconds = 120
  message_retention_seconds  = 345600
  fifo_queue                 = true
  deduplication_scope        = "messageGroup"
  fifo_throughput_limit      = "perMessageGroupId"

  tags = { Name = "ConsumerQueue-v3", ManagedBy = "Terraform" }
}

# ── SNS topic ─────────────────────────────────────────────────────────────────

resource "aws_sns_topic" "chat_topic" {
  name                  = "ChatMessageTopic-v3.fifo"
  fifo_topic            = true
  fifo_throughput_scope = "MessageGroup"

  tags = { Name = "ChatMessageTopic-v3", ManagedBy = "Terraform" }
}

# ── SQS queue policies (allow SNS to send) ────────────────────────────────────

locals {
  sns_send_policy = {
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "sns.amazonaws.com" }
      Action    = "sqs:SendMessage"
      Condition = { ArnEquals = { "aws:SourceArn" = aws_sns_topic.chat_topic.arn } }
    }]
  }
}

resource "aws_sqs_queue_policy" "broadcast_1_policy" {
  queue_url = aws_sqs_queue.chat_broadcast_queue_1.id
  policy    = jsonencode(merge(local.sns_send_policy, {
    Statement = [merge(local.sns_send_policy.Statement[0], {
      Resource = aws_sqs_queue.chat_broadcast_queue_1.arn
    })]
  }))
  depends_on = [aws_sns_topic.chat_topic]
}

resource "aws_sqs_queue_policy" "broadcast_2_policy" {
  queue_url = aws_sqs_queue.chat_broadcast_queue_2.id
  policy    = jsonencode(merge(local.sns_send_policy, {
    Statement = [merge(local.sns_send_policy.Statement[0], {
      Resource = aws_sqs_queue.chat_broadcast_queue_2.arn
    })]
  }))
  depends_on = [aws_sns_topic.chat_topic]
}

resource "aws_sqs_queue_policy" "consumer_queue_policy" {
  queue_url = aws_sqs_queue.consumer_queue.id
  policy    = jsonencode(merge(local.sns_send_policy, {
    Statement = [merge(local.sns_send_policy.Statement[0], {
      Resource = aws_sqs_queue.consumer_queue.arn
    })]
  }))
  depends_on = [aws_sns_topic.chat_topic]
}

# ── SNS subscriptions ─────────────────────────────────────────────────────────

resource "aws_sns_topic_subscription" "broadcast_1_sub" {
  topic_arn            = aws_sns_topic.chat_topic.arn
  protocol             = "sqs"
  endpoint             = aws_sqs_queue.chat_broadcast_queue_1.arn
  raw_message_delivery = true
}

resource "aws_sns_topic_subscription" "broadcast_2_sub" {
  topic_arn            = aws_sns_topic.chat_topic.arn
  protocol             = "sqs"
  endpoint             = aws_sqs_queue.chat_broadcast_queue_2.arn
  raw_message_delivery = true
}

resource "aws_sns_topic_subscription" "consumer_sub" {
  topic_arn            = aws_sns_topic.chat_topic.arn
  protocol             = "sqs"
  endpoint             = aws_sqs_queue.consumer_queue.arn
  raw_message_delivery = true
}

# ── Optional queues for server3 / server4 ────────────────────────────────────

resource "aws_sqs_queue" "chat_broadcast_queue_3" {
  count                      = var.server_count >= 3 ? 1 : 0
  name                       = "ChatBroadcastQueue3-v3.fifo"
  visibility_timeout_seconds = 30
  message_retention_seconds  = 345600
  fifo_queue                 = true
  deduplication_scope        = "messageGroup"
  fifo_throughput_limit      = "perMessageGroupId"
  tags = { Name = "ChatBroadcastQueue3-v3", ManagedBy = "Terraform" }
}

resource "aws_sqs_queue" "chat_broadcast_queue_4" {
  count                      = var.server_count >= 4 ? 1 : 0
  name                       = "ChatBroadcastQueue4-v3.fifo"
  visibility_timeout_seconds = 30
  message_retention_seconds  = 345600
  fifo_queue                 = true
  deduplication_scope        = "messageGroup"
  fifo_throughput_limit      = "perMessageGroupId"
  tags = { Name = "ChatBroadcastQueue4-v3", ManagedBy = "Terraform" }
}

resource "aws_sqs_queue_policy" "broadcast_3_policy" {
  count     = var.server_count >= 3 ? 1 : 0
  queue_url = aws_sqs_queue.chat_broadcast_queue_3[0].id
  policy    = jsonencode(merge(local.sns_send_policy, {
    Statement = [merge(local.sns_send_policy.Statement[0], {
      Resource = aws_sqs_queue.chat_broadcast_queue_3[0].arn
    })]
  }))
  depends_on = [aws_sns_topic.chat_topic]
}

resource "aws_sqs_queue_policy" "broadcast_4_policy" {
  count     = var.server_count >= 4 ? 1 : 0
  queue_url = aws_sqs_queue.chat_broadcast_queue_4[0].id
  policy    = jsonencode(merge(local.sns_send_policy, {
    Statement = [merge(local.sns_send_policy.Statement[0], {
      Resource = aws_sqs_queue.chat_broadcast_queue_4[0].arn
    })]
  }))
  depends_on = [aws_sns_topic.chat_topic]
}

resource "aws_sns_topic_subscription" "broadcast_3_sub" {
  count                = var.server_count >= 3 ? 1 : 0
  topic_arn            = aws_sns_topic.chat_topic.arn
  protocol             = "sqs"
  endpoint             = aws_sqs_queue.chat_broadcast_queue_3[0].arn
  raw_message_delivery = true
}

resource "aws_sns_topic_subscription" "broadcast_4_sub" {
  count                = var.server_count >= 4 ? 1 : 0
  topic_arn            = aws_sns_topic.chat_topic.arn
  protocol             = "sqs"
  endpoint             = aws_sqs_queue.chat_broadcast_queue_4[0].arn
  raw_message_delivery = true
}
