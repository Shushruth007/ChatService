variable "server_count" {
  description = "Number of chat server EC2 instances (1-4)"
  type        = number
  default     = 2
}

variable "consumer_count" {
  description = "Number of consumer EC2 instances (1-2)"
  type        = number
  default     = 1
}
