#!/bin/sh

set -e

url="$1"
arch="$2"
installdir="${3:-/opt/kcef/jcef}"

echo "Will try to download matching KCEF to $installdir, arch=$arch, api url=$url"

if [ -d "$installdir" ] && [ -f "$installdir/install.lock" ]; then
  echo "JCEF already downloaded to $installdir, nothing to do"
  exit 0
fi

if [ -z "$url" ]; then
  echo "Not downloading KCEF since no URL specified"
  exit 0
fi

arpath=/tmp/kcef/jcef.tar.gz
expath=/tmp/kcef/jcef
mkdir -p "$expath"

if [ ! -f "$arpath" ]; then
  os="${arch%%/*}"
  cpu="${arch#*/}"
  [ "$cpu" = "amd64" ] && cpu="x64"
  [ "$cpu" = "arm64" ] && cpu="aarch64"
  # Like the server: any link in the release notes or among its assets, whatever table layout the notes use.
  # The runtime (jbr_jcef) is preferred over the full SDK, and debug and musl builds are left out.
  # GitHub caps unauthenticated API calls per address, which shared build machines run out of: sign in when given a token
  set -- -fsS -H 'accept: application/vnd.github+json'
  if [ -s /run/secrets/github_token ]; then
    set -- "$@" -H "authorization: Bearer `cat /run/secrets/github_token`"
  fi
  release=""
  for attempt in 1 2 3 4; do
    release="`curl "$@" "$url" || true`"
    [ -n "$release" ] && break
    echo "Could not read the release page (attempt $attempt), retrying"
    sleep $((attempt * 10))
  done
  urls="`printf '%s' "$release" | jq -r '.body // "", (.assets[]?.browser_download_url)' |
    grep -oE '(https?://|www\.)[-a-zA-Z0-9+&@#/%?=~_|!:.;]*[-a-zA-Z0-9+&@#/%=~_|]' |
    grep -i 'jcef' | grep -i -- "$os-$cpu" | grep -E '\.tar\.gz$' | grep -v -i -E 'debug|musl' || true`"
  archive="`printf '%s\n' "$urls" | grep -v -i sdk | head -n1`"
  [ -n "$archive" ] || archive="`printf '%s\n' "$urls" | head -n1`"

  if [ -z "$archive" ]; then
    # an image without it would download it into the data volume at startup, which some hosts refuse
    echo "No suitable archive found on release page, failing the build"
    exit 1
  fi

  echo "Found suitable JCEF release: $archive"
  curl -# -L -H 'accept: application/x-tar' -o "$arpath" "$archive"
fi

set -xe
tar -C "$expath" -xf "$arpath"
# the runtime's own lib folder and release file, the shallowest ones in the archive
libfolder="`find "$expath" -maxdepth 3 -type d -name lib | awk '{ print length, $0 }' | sort -n | head -n1 | cut -d' ' -f2-`"
releasefile="`find "$expath" -maxdepth 3 -type f -name release | awk '{ print length, $0 }' | sort -n | head -n1 | cut -d' ' -f2-`"

if [ -z "$libfolder" ] || [ -z "$releasefile" ]; then
  echo "lib folder not found in extracted archive, aborting"
  rm -rf /tmp/kcef
  exit 0
fi

mkdir -p "$installdir"
rmdir "$installdir" # we abuse -p to make sure all parent directories are created, then delete the actual target, since mv would move the libfolder inside otherwise
mv "$libfolder" "$installdir"
mv "$releasefile" "$installdir"
# the archive is a whole Java runtime, but the server runs on the image's own: only keep what Chromium needs. The
# libraries stay, libjcef.so links to some of them
for unused in modules server ct.sym classlist jrt-fs.jar jfr jspawnhelper jexec jvm.cfg fonts security tzdb.dat \
  psfont.properties.ja psfontj2d.properties; do
  rm -rf "${installdir:?}/$unused"
done
chmod -R a+x "$installdir"
touch "$installdir/install.lock"
rm -rf /tmp/kcef
