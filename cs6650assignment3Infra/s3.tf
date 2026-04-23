resource "aws_s3_bucket" "war_files" {
  bucket        = "cs6650-war-files"
  force_destroy = true

  tags = { Name = "cs6650-war-files", ManagedBy = "Terraform" }
}

output "war_bucket_name" {
  value = aws_s3_bucket.war_files.bucket
}
