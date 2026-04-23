#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TF_DIR="$(dirname "$0")"
S3_BUCKET="cs6650-war-files"
KEY_FILE="$TF_DIR/cs6650-assignment3-v3-key.pem"
SSH_OPTS="-i $KEY_FILE -o StrictHostKeyChecking=no -o ConnectTimeout=10"

usage() {
  echo "Usage: $0 [server1|server2|server3|server|consumer|all]"
  echo "  server1   — deploy ChatServer-v3 WAR to server1"
  echo "  server2   — deploy ChatServer-v3 WAR to server2"
  echo "  server3   — deploy ChatServer-v3 WAR to server3"
  echo "  server    — deploy ChatServer-v3 WAR to all active servers"
  echo "  consumer  — deploy Consumer-v2 JAR to consumer"
  echo "  all       — deploy everything"
  exit 1
}

build_server() {
  echo "==> Building ChatServer-v3..."
  mvn -f "$REPO_ROOT/pom.xml" clean package -pl chat-common,ChatServer-v3 -am -q -DskipTests
}

build_consumer() {
  echo "==> Building Consumer-v2..."
  mvn -f "$REPO_ROOT/pom.xml" clean package -pl chat-common,Consumer-v2 -am -q -DskipTests
}

upload_server() {
  local WAR="$REPO_ROOT/ChatServer-v3/target/ChatServer-v3-1.0-SNAPSHOT.war"
  echo "==> Uploading ChatServer-v3 WAR to s3://$S3_BUCKET/ChatServer-v3/"
  aws s3 cp "$WAR" "s3://$S3_BUCKET/ChatServer-v3/ChatServer-v3-1.0-SNAPSHOT.war"
}

upload_consumer() {
  local JAR="$REPO_ROOT/Consumer-v2/target/Consumer-v2-1.0-SNAPSHOT.jar"
  echo "==> Uploading Consumer-v2 JAR to s3://$S3_BUCKET/Consumer-v2/"
  aws s3 cp "$JAR" "s3://$S3_BUCKET/Consumer-v2/Consumer-v2-1.0-SNAPSHOT.jar"
}

get_tf_output() {
  terraform -chdir="$TF_DIR" output -raw "$1" 2>/dev/null
}

deploy_war_to_host() {
  local HOST="$1"
  local LABEL="$2"
  echo "==> Deploying ChatServer-v3 to $LABEL ($HOST)..."
  ssh $SSH_OPTS "ec2-user@$HOST" bash << 'REMOTE'
    set -euo pipefail
    aws s3 cp s3://cs6650-war-files/ChatServer-v3/ChatServer-v3-1.0-SNAPSHOT.war \
      /tmp/ChatServer-v3.war
    sudo systemctl stop tomcat || true
    rm -rf /opt/tomcat9/webapps/ChatServer-v3 /opt/tomcat9/webapps/ChatServer-v3.war
    cp /tmp/ChatServer-v3.war /opt/tomcat9/webapps/ChatServer-v3.war
    sudo systemctl start tomcat
    echo "Tomcat restarted on $(hostname)"
REMOTE
}

deploy_consumer_to_host() {
  local HOST="$1"
  echo "==> Deploying Consumer-v2 to consumer ($HOST)..."
  ssh $SSH_OPTS "ec2-user@$HOST" bash << 'REMOTE'
    set -euo pipefail
    aws s3 cp s3://cs6650-war-files/Consumer-v2/Consumer-v2-1.0-SNAPSHOT.jar \
      /tmp/Consumer.jar
    sudo systemctl stop consumer || true
    sudo cp /tmp/Consumer.jar /opt/consumer/Consumer.jar
    sudo systemctl start consumer
    echo "Consumer restarted on $(hostname)"
REMOTE
}

TARGET="${1:-all}"

case "$TARGET" in
  server1)
    build_server
    upload_server
    SERVER1_IP="$(get_tf_output server1_public_ip)"
    deploy_war_to_host "$SERVER1_IP" "server1"
    ;;
  server2)
    build_server
    upload_server
    SERVER2_IP="$(get_tf_output server2_public_ip)"
    deploy_war_to_host "$SERVER2_IP" "server2"
    ;;
  server3)
    build_server
    upload_server
    SERVER3_IP="$(get_tf_output server3_public_ip)"
    deploy_war_to_host "$SERVER3_IP" "server3"
    ;;
  server)
    build_server
    upload_server
    SERVER1_IP="$(get_tf_output server1_public_ip)"
    SERVER2_IP="$(get_tf_output server2_public_ip)"
    deploy_war_to_host "$SERVER1_IP" "server1"
    deploy_war_to_host "$SERVER2_IP" "server2"
    SERVER3_IP="$(get_tf_output server3_public_ip)"
    [ "$SERVER3_IP" != "N/A" ] && deploy_war_to_host "$SERVER3_IP" "server3"
    SERVER4_IP="$(get_tf_output server4_public_ip)"
    [ "$SERVER4_IP" != "N/A" ] && deploy_war_to_host "$SERVER4_IP" "server4"
    ;;
  consumer)
    build_consumer
    upload_consumer
    CONSUMER_IP="$(get_tf_output consumer_public_ip)"
    deploy_consumer_to_host "$CONSUMER_IP"
    ;;
  all)
    build_server
    build_consumer
    upload_server
    upload_consumer
    SERVER1_IP="$(get_tf_output server1_public_ip)"
    SERVER2_IP="$(get_tf_output server2_public_ip)"
    CONSUMER_IP="$(get_tf_output consumer_public_ip)"
    deploy_war_to_host "$SERVER1_IP" "server1"
    deploy_war_to_host "$SERVER2_IP" "server2"
    SERVER3_IP="$(get_tf_output server3_public_ip)"
    [ "$SERVER3_IP" != "N/A" ] && deploy_war_to_host "$SERVER3_IP" "server3"
    SERVER4_IP="$(get_tf_output server4_public_ip)"
    [ "$SERVER4_IP" != "N/A" ] && deploy_war_to_host "$SERVER4_IP" "server4"
    deploy_consumer_to_host "$CONSUMER_IP"
    ;;
  *)
    usage
    ;;
esac

echo "==> Done."
