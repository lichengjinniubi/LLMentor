#!/usr/bin/env bash
# 在全新的 Ubuntu/Debian 服务器上安装并启动 PgVector、Neo4j、MinIO。
# 本脚本只负责安装全新环境，不备份或迁移旧数据。
set -Eeuo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")"

if (( EUID == 0 )); then
  SUDO=()
else
  SUDO=(sudo)
fi

# 仅在缺少依赖时安装，已有 Docker 的服务器不会重装。
if ! command -v docker >/dev/null 2>&1 || ! command -v curl >/dev/null 2>&1; then
  if ! command -v apt-get >/dev/null 2>&1; then
    echo "错误：自动安装目前仅支持 Ubuntu/Debian，请先手动安装 Docker 和 curl。" >&2
    exit 1
  fi
  "${SUDO[@]}" apt-get update
  "${SUDO[@]}" apt-get install -y docker.io curl
fi

if ! "${SUDO[@]}" docker compose version >/dev/null 2>&1; then
  "${SUDO[@]}" apt-get install -y docker-compose-v2
fi

"${SUDO[@]}" systemctl enable --now docker

if [[ ! -f .env ]]; then
  cp .env.example .env
  chmod 600 .env
  echo "已生成 .env。请先修改其中三个 CHANGE_ME 密码，再重新执行 ./install.sh。"
  exit 1
fi

# 加载 .env，供目录创建和密码检查使用；Compose 启动时会再次读取它。
set -a
# shellcheck disable=SC1091
source .env
set +a

if [[ "${POSTGRES_PASSWORD:-}" == CHANGE_ME* || \
      "${NEO4J_PASSWORD:-}" == CHANGE_ME* || \
      "${MINIO_ROOT_PASSWORD:-}" == CHANGE_ME* ]]; then
  echo "错误：请先把 .env 中的 CHANGE_ME 密码全部替换为真实密码。" >&2
  exit 1
fi

# 防止误接管或覆盖通过 docker run 创建的同名现有容器。
for name in pgvector neo4j minio-server; do
  if "${SUDO[@]}" docker container inspect "$name" >/dev/null 2>&1; then
    project=$("${SUDO[@]}" docker inspect "$name" \
      --format '{{ index .Config.Labels "com.docker.compose.project" }}')
    if [[ "$project" != "llmentor-infra" ]]; then
      echo "错误：服务器已存在非本安装包创建的容器 $name，为避免影响现有服务，脚本已停止。" >&2
      exit 1
    fi
  fi
done

PGVECTOR_DATA_DIR=${PGVECTOR_DATA_DIR:-/home/docker_pgvector}
NEO4J_DATA_DIR=${NEO4J_DATA_DIR:-/home/ubuntu/neo4j/data}
NEO4J_LOGS_DIR=${NEO4J_LOGS_DIR:-/home/ubuntu/neo4j/logs}
NEO4J_CONF_DIR=${NEO4J_CONF_DIR:-/home/ubuntu/neo4j/conf}
MINIO_DATA_DIR=${MINIO_DATA_DIR:-/mnt/data/minio}

"${SUDO[@]}" mkdir -p \
  "$PGVECTOR_DATA_DIR" \
  "$NEO4J_DATA_DIR" \
  "$NEO4J_LOGS_DIR" \
  "$NEO4J_CONF_DIR" \
  "$MINIO_DATA_DIR"

# config 只校验配置；up -d 才会真正拉取镜像和创建容器。
"${SUDO[@]}" docker compose --env-file .env config --quiet
"${SUDO[@]}" docker compose --env-file .env up -d
"${SUDO[@]}" docker compose --env-file .env ps

cat <<EOF

安装命令已执行完成。可稍后使用以下命令检查：
  sudo docker compose --env-file .env ps
  sudo docker exec pgvector pg_isready -U ${POSTGRES_USER:-pgvector} -d ${POSTGRES_DB:-rag_test}
  curl http://127.0.0.1:7474
  curl http://127.0.0.1:9000/minio/health/ready

端口：PgVector 5433；Neo4j 7474/7687；MinIO 9000/9001。
真实密码保存在当前目录的 .env，请勿提交到公开仓库。
EOF
