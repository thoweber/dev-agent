#!/usr/bin/env bash
set -euo pipefail

DEST_DIR="${HOME}/.local/bin"
BINARY_NAME="dev-agent"
SOURCE_PATH=""
DRY_RUN=false

usage() {
  cat <<'EOF'
Usage: scripts/install.sh [OPTIONS]

Installs the compiled dev-agent native binary to ~/.local/bin/dev-agent
across Tier-1 platforms (Linux, macOS, WSL2).

Options:
  --source PATH   Path to built native runner binary (auto-detected under target/*-runner)
  --dest DIR      Destination bin directory (default: ~/.local/bin)
  --dry-run       Print actions without copying files
  -h, --help      Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --source)
      if [[ $# -lt 2 || -z "${2:-}" ]]; then
        echo "Error: --source requires a value." >&2
        usage >&2
        exit 2
      fi
      SOURCE_PATH="$2"
      shift 2
      ;;
    --dest)
      if [[ $# -lt 2 || -z "${2:-}" ]]; then
        echo "Error: --dest requires a value." >&2
        usage >&2
        exit 2
      fi
      DEST_DIR="$2"
      shift 2
      ;;
    --dry-run)
      DRY_RUN=true
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

detect_platform() {
  local uname_s
  uname_s="$(uname -s)"
  if [[ "${uname_s}" == "Darwin" ]]; then
    echo "macOS"
  elif [[ -n "${WSL_DISTRO_NAME:-}" ]]; then
    echo "WSL2 (${WSL_DISTRO_NAME})"
  else
    echo "${uname_s}"
  fi
}

if [[ -z "${SOURCE_PATH}" ]]; then
  for candidate in target/*-runner; do
    if [[ -f "${candidate}" ]]; then
      SOURCE_PATH="${candidate}"
      break
    fi
  done
fi

if [[ -z "${SOURCE_PATH}" || ! -f "${SOURCE_PATH}" ]]; then
  echo "Error: native binary not found. Build it with './mvnw package -Dnative' or pass --source PATH." >&2
  exit 1
fi

PLATFORM="$(detect_platform)"
DEST_PATH="${DEST_DIR}/${BINARY_NAME}"

if [[ "${DRY_RUN}" == "true" ]]; then
  echo "[dry-run] platform=${PLATFORM} install '${SOURCE_PATH}' -> '${DEST_PATH}' (mode 0755)"
  exit 0
fi

mkdir -p "${DEST_DIR}"
if [[ -d "${DEST_PATH}" ]]; then
  echo "Error: destination path '${DEST_PATH}' is a directory." >&2
  exit 1
fi
install -m 0755 "${SOURCE_PATH}" "${DEST_PATH}"
echo "Installed dev-agent for ${PLATFORM} at ${DEST_PATH}"

case ":${PATH}:" in
  *":${DEST_DIR}:"*) ;;
  *)
    echo "Warning: '${DEST_DIR}' is not in PATH. Add it to your shell profile." >&2
    ;;
esac
