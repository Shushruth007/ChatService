#!/usr/bin/env bash
# test_consumer_configs.sh — sweep BatchWriter BATCH_SIZE and FLUSH_INTERVAL_MS
# Metrics collected per run:
#   - throughput / p50 / p95 / p99 from ChatClient
#   - dbRowsPerSec + consumedPerSec from consumer systemd journal
#   - RDS Write IOPS from CloudWatch (sampled after drain)
#   - SQS consumer queue drain time
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
TF_DIR="$REPO_ROOT/cs6650assignment3Infra"
KEY_FILE="$TF_DIR/cs6650-assignment3-v3-key.pem"
SSH_OPTS="-i $KEY_FILE -o StrictHostKeyChecking=no -o ConnectTimeout=15"
ALB="cs6650-chat-alb-v3-1852990516.us-west-2.elb.amazonaws.com"
CONSUMER_QUEUE_URL="https://sqs.us-west-2.amazonaws.com/949744447842/ConsumerQueue-v3.fifo"
RDS_ID="cs6650-postgres-v3"
REGION="us-west-2"
RESULTS_DIR="$(dirname "$0")/results"

CONSUMER_IP="$(terraform -chdir="$TF_DIR" output -raw consumer_public_ip)"

# ── helpers ────────────────────────────────────────────────────────────────────

set_consumer_config() {
  local batch=$1 flush=$2
  echo "  Configuring consumer: BATCH_SIZE=$batch  FLUSH_INTERVAL_MS=$flush"
  ssh $SSH_OPTS "ec2-user@$CONSUMER_IP" bash << REMOTE
    sudo mkdir -p /etc/systemd/system/consumer.service.d
    sudo tee /etc/systemd/system/consumer.service.d/batch.conf > /dev/null << EOF
[Service]
Environment="BATCH_SIZE=$batch"
Environment="FLUSH_INTERVAL_MS=$flush"
EOF
    sudo systemctl daemon-reload
    sudo systemctl restart consumer
    sleep 3
    sudo systemctl is-active consumer
REMOTE
}

wait_sqs_drain() {
  echo "  Waiting for SQS consumer queue to drain..."
  local start=$SECONDS
  while true; do
    local depth
    depth=$(aws sqs get-queue-attributes --region "$REGION" \
      --queue-url "$CONSUMER_QUEUE_URL" \
      --attribute-names ApproximateNumberOfMessages \
      --query 'Attributes.ApproximateNumberOfMessages' --output text 2>/dev/null || echo "0")
    [ "$depth" -le 0 ] 2>/dev/null && break
    elapsed=$((SECONDS - start))
    echo "    queue depth: $depth  (${elapsed}s elapsed)"
    sleep 5
  done
  echo "  Drained in $((SECONDS - start))s"
  echo $((SECONDS - start))
}

collect_consumer_stats() {
  local label=$1
  echo "  Collecting consumer stats from journal..."
  ssh $SSH_OPTS "ec2-user@$CONSUMER_IP" \
    "sudo journalctl -u consumer --since '5 minutes ago' --no-pager -o cat 2>/dev/null \
       | grep consumer_stats | tail -5" \
    > "$RESULTS_DIR/${label}_consumer.log" 2>/dev/null || true
  cat "$RESULTS_DIR/${label}_consumer.log"
}

collect_rds_iops() {
  # CloudWatch Write IOPS — average over last 5 minutes
  aws cloudwatch get-metric-statistics --region "$REGION" \
    --namespace AWS/RDS --metric-name WriteIOPS \
    --dimensions Name=DBInstanceIdentifier,Value="$RDS_ID" \
    --start-time "$(date -u -v-5M +%Y-%m-%dT%H:%M:%SZ 2>/dev/null \
                    || date -u --date='5 minutes ago' +%Y-%m-%dT%H:%M:%SZ)" \
    --end-time "$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
    --period 300 --statistics Average \
    --query 'sort_by(Datapoints, &Timestamp)[-1].Average' \
    --output text 2>/dev/null || echo "N/A"
}

parse_consumer_throughput() {
  local label=$1
  # pull the best (highest) dbRowsPerSec from the log lines
  grep -o '"dbRowsPerSec":[0-9.]*' "$RESULTS_DIR/${label}_consumer.log" 2>/dev/null \
    | awk -F: '{print $2}' | sort -n | tail -1 || echo "N/A"
}

# ── build ──────────────────────────────────────────────────────────────────────

echo "==> Building Consumer-v2..."
mvn -f "$REPO_ROOT/pom.xml" clean package -pl chat-common,Consumer-v2 -am -q -DskipTests
aws s3 cp "$REPO_ROOT/Consumer-v2/target/Consumer-v2-1.0-SNAPSHOT.jar" \
  "s3://cs6650-war-files/Consumer-v2/Consumer-v2-1.0-SNAPSHOT.jar"
ssh $SSH_OPTS "ec2-user@$CONSUMER_IP" bash << 'REMOTE'
  aws s3 cp s3://cs6650-war-files/Consumer-v2/Consumer-v2-1.0-SNAPSHOT.jar /tmp/Consumer.jar
  sudo cp /tmp/Consumer.jar /opt/consumer/Consumer.jar
REMOTE

echo "==> Building ChatClient-v3..."
mvn -f "$REPO_ROOT/pom.xml" clean package -pl chat-common,ChatClient-v3 -am -q -DskipTests

# ── test matrix ────────────────────────────────────────────────────────────────
# Format: "label  batch_size  flush_ms"
# 5 tests: explore batch size at fixed low flush, then flush interval at fixed good batch

CONFIGS=(
  "b100_f100    100   100"
  "b500_f100    500   100"
  "b1000_f100  1000   100"
  "b500_f500    500   500"
  "b1000_f500  1000   500"
)

SUMMARY_FILE="$RESULTS_DIR/summary.txt"
echo "Consumer Config Tuning — $(date)"                                      > "$SUMMARY_FILE"
echo "LOAD_TEST_SESSIONS=30000  RDS=$RDS_ID"                                >> "$SUMMARY_FILE"
echo "════════════════════════════════════════════════════════════════════" >> "$SUMMARY_FILE"

for entry in "${CONFIGS[@]}"; do
  read -r label batch flush <<< "$entry"
  echo
  echo "══ Config: $label  (batch=$batch  flush=${flush}ms) ══"

  set_consumer_config "$batch" "$flush"

  echo "  Running load test (30,000 sessions)..."
  java -jar "$REPO_ROOT/ChatClient-v3/target/ChatClient-v3-1.0-SNAPSHOT.jar" "$ALB" \
    2>&1 | tee "/tmp/loadtest_consumer_$label.log"
  cp "$REPO_ROOT/results.csv" "$RESULTS_DIR/$label.csv"

  drain_secs=$(wait_sqs_drain)
  collect_consumer_stats "$label"
  iops=$(collect_rds_iops)
  db_rows_per_sec=$(parse_consumer_throughput "$label")

  client_stats=$(grep -E "wall-clock|throughput|p50|p95|p99|retries" \
    "/tmp/loadtest_consumer_$label.log" | sed 's/^/    /')

  {
    echo
    echo "── $label  batch=$batch  flush=${flush}ms ──"
    echo "$client_stats"
    echo "    drain time  : ${drain_secs}s"
    echo "    db rows/sec : $db_rows_per_sec"
    echo "    rds write iops (CW): $iops"
  } | tee -a "$SUMMARY_FILE"
done

echo
echo "==> All configs tested. Summary:"
cat "$SUMMARY_FILE"
echo
echo "Results in tests/consumer-tuning/results/"
