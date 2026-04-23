#!/usr/bin/env bash
# test_worker_configs.sh — run smaller load tests across server worker configurations
# Usage: ./test_worker_configs.sh
# Results are written to worker_results/<label>.csv and summarised in worker_results/summary.txt
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")" && pwd)"
TF_DIR="$REPO_ROOT/cs6650assignment3Infra"
KEY_FILE="$TF_DIR/cs6650-assignment3-v3-key.pem"
SSH_OPTS="-i $KEY_FILE -o StrictHostKeyChecking=no -o ConnectTimeout=15"
ALB="cs6650-chat-alb-v3-1852990516.us-west-2.elb.amazonaws.com"
RESULTS_DIR="$REPO_ROOT/worker_results"

mkdir -p "$RESULTS_DIR"

SERVER1_IP="$(terraform -chdir="$TF_DIR" output -raw server1_public_ip)"
SERVER2_IP="$(terraform -chdir="$TF_DIR" output -raw server2_public_ip)"

# ── helpers ────────────────────────────────────────────────────────────────────

set_worker_config() {
  local pub=$1 lst=$2
  echo "  Configuring servers: PUBLISHER_THREADS=$pub  LISTENER_THREADS=$lst"
  for HOST in "$SERVER1_IP" "$SERVER2_IP"; do
    ssh $SSH_OPTS "ec2-user@$HOST" bash << REMOTE
      sudo mkdir -p /etc/systemd/system/tomcat.service.d
      sudo tee /etc/systemd/system/tomcat.service.d/workers.conf > /dev/null << EOF
[Service]
Environment="PUBLISHER_THREADS=$pub"
Environment="LISTENER_THREADS=$lst"
EOF
      sudo systemctl daemon-reload
      sudo systemctl restart tomcat
REMOTE
  done
}

wait_healthy() {
  echo "  Waiting for servers to be healthy..."
  for HOST in "$SERVER1_IP" "$SERVER2_IP"; do
    for i in $(seq 1 20); do
      CODE=$(curl -s -o /dev/null -w "%{http_code}" --max-time 3 \
               "http://$HOST:8080/ChatServer-v3/health" 2>/dev/null || echo "000")
      [ "$CODE" = "200" ] && break
      sleep 3
    done
    echo "    $HOST: healthy"
  done
}

run_test() {
  local label=$1
  echo "  Running load test (15,000 sessions)..."
  java -jar "$REPO_ROOT/ChatClient-v3/target/ChatClient-v3-1.0-SNAPSHOT.jar" "$ALB" \
    2>&1 | tee "/tmp/loadtest_$label.log"
  cp "$REPO_ROOT/results.csv" "$RESULTS_DIR/$label.csv"
  echo "  Saved → worker_results/$label.csv"
}

parse_summary() {
  local label=$1
  grep -E "wall-clock|throughput|p50|p95|p99|retries" "/tmp/loadtest_$label.log" \
    | sed "s/^/  /"
}

# ── build once ─────────────────────────────────────────────────────────────────

echo "==> Building ChatClient-v3..."
mvn -f "$REPO_ROOT/pom.xml" clean package -pl chat-common,ChatClient-v3 -am -q -DskipTests
echo "    Build complete"

echo "==> Building ChatServer-v3 (env-var config)..."
mvn -f "$REPO_ROOT/pom.xml" clean package -pl chat-common,ChatServer-v3 -am -q -DskipTests
aws s3 cp "$REPO_ROOT/ChatServer-v3/target/ChatServer-v3-1.0-SNAPSHOT.war" \
  "s3://cs6650-war-files/ChatServer-v3/ChatServer-v3-1.0-SNAPSHOT.war"

# pull new WAR onto each server (without changing config)
for HOST in "$SERVER1_IP" "$SERVER2_IP"; do
  ssh $SSH_OPTS "ec2-user@$HOST" bash << 'REMOTE'
    aws s3 cp s3://cs6650-war-files/ChatServer-v3/ChatServer-v3-1.0-SNAPSHOT.war /tmp/ChatServer-v3.war
    sudo systemctl stop tomcat || true
    rm -rf /opt/tomcat9/webapps/ChatServer-v3 /opt/tomcat9/webapps/ChatServer-v3.war
    cp /tmp/ChatServer-v3.war /opt/tomcat9/webapps/ChatServer-v3.war
REMOTE
done

# ── test matrix ────────────────────────────────────────────────────────────────
# Format: "label  publisher_threads  listener_threads"

CONFIGS=(
  "pub5_lst5     5   5"
  "pub10_lst10  10  10"
  "pub20_lst10  20  10"
  "pub10_lst20  10  20"
  "pub20_lst20  20  20"
)

SUMMARY_FILE="$RESULTS_DIR/summary.txt"
echo "Worker Config Tuning — $(date)" > "$SUMMARY_FILE"
echo "LOAD_TEST_SESSIONS=15000  ALB=$ALB" >> "$SUMMARY_FILE"
echo "════════════════════════════════════════════════════════════" >> "$SUMMARY_FILE"

for entry in "${CONFIGS[@]}"; do
  read -r label pub lst <<< "$entry"
  echo
  echo "══ Config: $label  (publisher=$pub  listener=$lst) ══"

  set_worker_config "$pub" "$lst"
  wait_healthy
  run_test "$label"

  echo >> "$SUMMARY_FILE"
  echo "── $label  publisher=$pub  listener=$lst ──" >> "$SUMMARY_FILE"
  parse_summary "$label" | tee -a "$SUMMARY_FILE"
done

echo
echo "==> All configs tested. Summary:"
cat "$SUMMARY_FILE"
echo
echo "CSVs saved in worker_results/"
