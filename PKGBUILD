pkgname=smallthingz.bettermail
pkgver=0.1.0
pkgrel=43
conflicts=(itsmesamey.mymail)
replaces=(itsmesamey.mymail)
pkgdesc='Qt mail client with a shared Rust engine'
arch=(x86_64)
url=https://github.com/ItsMeSamey/mymail
license=(MIT Apache-2.0)
depends=(qt6-base qt6-svg libglvnd libgcc libstdc++ glibc hicolor-icon-theme
         libmysync 'mysync-client-abi=1' 'libmysync.so=1-64'
         'mysync-client-mail-owned=1' 'mysync-ore1-mail-owned=1')
makedepends=(cargo cmake)
options=(!debug !lto !strip)

build() {
  cmake -S "$startdir/qt" -B "$srcdir/gui" -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX=/usr -DCMAKE_SKIP_RPATH=ON
  cmake --build "$srcdir/gui"
}

check() {
  local elf="$srcdir/gui/bin/mymail"
  local gui="$srcdir/gui/lib/mymail/libmymail-gui.so"
  readelf -dW "$elf" | grep -F 'Shared library: [libmysync.so.1]' || return 1
  nm -D --undefined-only "$elf" | grep -E 'mysync_v1_mail_seed_credentials(@|$)' || return 1
  readelf -dW "$gui" | grep -F 'Library soname: [libmymail-gui.so]' || return 1
  nm -D --defined-only "$gui" | grep -E ' T mymail_gui_main$' || return 1
  # package() stages the build outputs directly. Never ship build-host
  # library search paths, including an empty trailing path component.
  local binary dynamic
  for binary in "$elf" "$gui"; do
    dynamic=$(readelf -dW "$binary") || return 1
    if grep -Eq '\((RPATH|RUNPATH)\)' <<< "$dynamic"; then
      printf '%s\n' "Unexpected runtime search path in $binary" >&2
      return 1
    fi
  done
  local sections
  sections=$(readelf -SW "$gui") || return 1
  if grep -Eq '[[:space:]]\.(symtab|debug_[^[:space:]]*|zdebug_[^[:space:]]*)[[:space:]]' <<< "$sections"; then
    printf '%s\n' 'MyMail release GUI library contains non-runtime symbols or debug sections' >&2
    return 1
  fi
}

package() {
  # One executable. The genuine GUI library is loaded only on a GUI launch.
  install -Dm755 "$srcdir/gui/bin/mymail" "$pkgdir/usr/bin/mymail"
  install -Dm644 "$srcdir/gui/lib/mymail/libmymail-gui.so" "$pkgdir/usr/lib/mymail/libmymail-gui.so"
  install -Dm644 "$startdir/qt/smallthingz.bettermail.desktop" "$pkgdir/usr/share/applications/smallthingz.bettermail.desktop"
  install -Dm644 "$startdir/qt/desktop-launcher.svg" "$pkgdir/usr/share/icons/hicolor/scalable/apps/smallthingz.bettermail.svg"
  # Only private self-use may omit our own MIT text; inherited notices stay.
  if [[ ${MY_LOCAL_PACKAGE:-0} != 1 ]]; then
    install -Dm644 "$startdir/LICENSE" "$pkgdir/usr/share/licenses/$pkgname/LICENSE"
  fi
  install -Dm644 "$startdir/LICENSE-APACHE" "$pkgdir/usr/share/licenses/$pkgname/LICENSE-APACHE" || return 1
  install -Dm644 "$startdir/NOTICE" "$pkgdir/usr/share/licenses/$pkgname/NOTICE" || return 1
  # Export retained notices only with an explicit private, durable store.
  if [[ ${MY_LOCAL_PACKAGE:-0} == 1 && -n ${MY_LOCAL_NOTICE_DIR:-} ]]; then
    python3 -I -B "$startdir/packaging/local_notice_store.py" \
      --stage-root "$pkgdir" --notice-root "$pkgdir/usr/share/licenses/$pkgname" \
      --external "$MY_LOCAL_NOTICE_DIR" --package "$pkgname" --exclude-root "$srcdir" --exclude-root "$HOME/.tmp" --exclude-root "$PWD/.tmp" || return 1
  fi
}
