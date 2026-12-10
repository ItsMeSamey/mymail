#!/bin/bash
# Test Python scripts and dependencies in a temporary environment
# Usage: ./scripts/test_python_scripts.sh

set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# Cleanup function
cleanup() {
    if [ -n "$VENV_DIR" ] && [ -d "$VENV_DIR" ]; then
        deactivate 2>/dev/null || true
        rm -rf "$VENV_DIR"
    fi
}

# Print guidance when dependency installs fail under --require-hashes.
on_install_error() {
    echo ""
    echo "Dependency install failed. See scripts/README.md for updating requirements.txt hashes."
}

# Ensure cleanup happens on exit
trap cleanup EXIT
# Print instructions if a command fails (e.g., missing hashes).
trap on_install_error ERR

echo "Python Scripts Test"
echo "==================="
echo ""

# Check if Python is available
if ! command -v python3 &> /dev/null; then
    echo "✗ Error: python3 not found"
    exit 1
fi

echo "✓ Python: $(python3 --version)"

# Create temporary virtual environment
VENV_DIR=$(mktemp -d)
python3 -m venv "$VENV_DIR" > /dev/null 2>&1
source "$VENV_DIR/bin/activate"

# Install dependencies
echo "Installing dependencies..."
pip install --quiet -r "$SCRIPT_DIR/requirements.txt"
echo "✓ Dependencies installed"
echo ""

# Test scripts compile
echo "Testing script compile..."
echo ""
python3 -m py_compile "$SCRIPT_DIR/ci/render-notes.py" && echo "  ✓ render-notes.py"
python3 -m py_compile "$SCRIPT_DIR/changelog/generate_changelog_json.py" && echo "  ✓ changelog scripts"
python3 -m unittest discover -s "$SCRIPT_DIR/changelog" -p 'test_*.py'
# Native runtime producer regressions are Rust source, including locale and fingerprint parity.
cargo test --locked --manifest-path "$SCRIPT_DIR/../native/android-runtime/producer/Cargo.toml" --target-dir "$VENV_DIR/native-runtime-target"
if [ -n "${MAIL_PORTABLE_UI_SOURCE:-}" ]; then
    cargo test --locked --manifest-path "$SCRIPT_DIR/../native/android-runtime/producer/Cargo.toml" --target-dir "$VENV_DIR/native-runtime-target" pinned_archive_locale_regressions -- --ignored
fi
# Renderer preparation now has a standalone Rust test harness.
rustc --edition=2024 --test "$SCRIPT_DIR/../native/mail-renderer/producer/main.rs" -o "$VENV_DIR/renderer-producer-tests"
"$VENV_DIR/renderer-producer-tests"
python3 -m py_compile "$SCRIPT_DIR/ci/contributor_list.py" && echo "  ✓ contributor_list.py"

echo ""
echo "✓ All tests passed!"
