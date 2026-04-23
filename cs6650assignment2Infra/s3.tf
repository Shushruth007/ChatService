resource "aws_s3_bucket" "war_files" {
  bucket = "cs6650-war-files"

  tags = {
    Name        = "cs6650-war-files"
    Environment = "Development"
    ManagedBy   = "Terraform"
  }
}

resource "aws_s3_bucket_versioning" "war_files" {
  bucket = aws_s3_bucket.war_files.id

  versioning_configuration {
    status = "Enabled"
  }
}

output "war_bucket_name" {
  value = aws_s3_bucket.war_files.bucket
}
