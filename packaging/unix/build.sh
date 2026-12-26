#!/usr/bin/env bash
set -euo pipefail

rid=$1
binary=$2
out=$3
version=$("$binary" --version)
source_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo_dir=$(cd -- "$source_dir/../.." && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/passload-package.XXXXXX")
trap 'rm -rf -- "$work"' EXIT
install_licenses() {
  local destination=$1
  mkdir -p "$destination/third-party"
  install -m 0644 "$repo_dir/LICENSE" "$repo_dir/NOTICE" "$destination/"
  if [[ "$rid" == linux-* ]]; then
    install -m 0644 "$repo_dir/licenses/"{Barlow-OFL,Linux-MIT}.txt "$destination/third-party/"
  fi
  install -m 0644 "$repo_dir/licenses/"{ASP.NET-Notices,DotNet-MIT,DotNet-Notices,Mono.Nat-MIT,QRCoder-MIT}.txt "$destination/third-party/"
}

mkdir -p "$out"
install_licenses "$work/archive"
install -m 0755 "$binary" "$work/archive/passload"
tar -czf "$out/passload-$rid.tar.gz" -C "$work/archive" passload LICENSE NOTICE third-party

if [[ "$rid" == osx-* ]]; then
  stage="$work/pkg"
  mkdir -p "$stage/bin" "$stage/libexec/passload"
  install -m 0755 "$binary" "$stage/libexec/passload/passload"
  install_licenses "$stage/share/licenses/passload"
  ln -s ../libexec/passload/passload "$stage/bin/passload"
  pkgbuild --root "$stage" --identifier site.aymen.passload --version "$version" \
    --install-location /usr/local --ownership recommended "$out/passload-$rid.pkg"
  exit
fi

case "$rid" in
  linux-x64) deb_arch=amd64; rpm_arch=x86_64 ;;
  linux-arm64) deb_arch=arm64; rpm_arch=aarch64 ;;
  *) echo "Architecture de paquet inconnue" >&2; exit 1 ;;
esac

stage="$work/deb"
install -Dm0755 "$binary" "$stage/usr/lib/passload/passload"
install -Dm0644 "$source_dir/site.aymen.Passload.desktop" "$stage/usr/share/applications/site.aymen.Passload.desktop"
install -Dm0644 "$source_dir/site.aymen.Passload.metainfo.xml" "$stage/usr/share/metainfo/site.aymen.Passload.metainfo.xml"
install -Dm0644 "$source_dir/site.aymen.Passload.png" "$stage/usr/share/icons/hicolor/128x128/apps/site.aymen.Passload.png"
install_licenses "$stage/usr/share/doc/passload"
install -m 0644 "$repo_dir/NOTICE" "$stage/usr/share/doc/passload/copyright"
mkdir -p "$stage/usr/bin" "$stage/DEBIAN"
ln -s ../lib/passload/passload "$stage/usr/bin/passload"
printf 'deb\n' > "$stage/usr/lib/passload/package-format"
cat > "$stage/DEBIAN/control" <<EOF
Package: passload
Version: $version
Architecture: $deb_arch
Section: net
Priority: optional
Maintainer: mertioz <mertioz@users.noreply.github.com>
Depends: libc6, libgcc-s1, libstdc++6, libgssapi-krb5-2, zlib1g, libicu70 | libicu72 | libicu74 | libicu76 | libicu78, libssl3t64 | libssl3, ca-certificates
Recommends: libx11-6, libice6, libsm6, libfontconfig1, libxrandr2, xdg-utils
Homepage: https://github.com/mertioz/passload
Description: Temporary direct file sharing
 Create temporary HTTPS download links for the files you choose to share.
EOF
dpkg-deb --root-owner-group --build "$stage" "$out/passload-$rid.deb"

rpm_stage="$work/rpm-files"
mkdir -p "$rpm_stage"
cp -a "$stage/usr" "$rpm_stage/"
printf 'rpm\n' > "$rpm_stage/usr/lib/passload/package-format"
rm -- "$rpm_stage/usr/share/doc/passload/copyright"
mkdir -p "$rpm_stage/usr/share/licenses"
mv -- "$rpm_stage/usr/share/doc/passload" "$rpm_stage/usr/share/licenses/passload"
rpmbuild -bb --target "$rpm_arch" --define "_topdir $work/rpm" \
  --define "passload_source $rpm_stage" --define "passload_version $version" "$source_dir/passload.spec"
cp "$work/rpm/RPMS/$rpm_arch/passload-$version-1.$rpm_arch.rpm" "$out/passload-$rid.rpm"

# Include both architectures in the existing Linux Sigstore attestation.
python3 -IB "$repo_dir/packaging/linux/build.py" \
  --archive "$out/passload-$rid.tar.gz" --output "$out/passload-$rid.run"
if [[ "${GITHUB_ACTIONS:-}" == true ]]; then
  python3 -B "$repo_dir/packaging/linux/check.py" "$out/passload-$rid.run"
  dotnet run --project "$repo_dir/tests/Passload.LinuxChecks" -c Release -- "$work/screens"
fi
