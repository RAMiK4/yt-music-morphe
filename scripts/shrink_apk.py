"""Writes a patched APK again, smaller, with the same files.

Morphe CLI compresses the patched DEX files at its fastest level, and merging a split bundle stores files
uncompressed that the stock app compresses. Here every compressed file is compressed again at the best level, the
files the stock app compresses (in the APK or the APKs of the bundle) are compressed again, and with --compress-libs
the native libraries too (only for an app that extracts them on install, extractNativeLibs=true). Other files stored
uncompressed stay so (resources.arsc, files the app maps from the APK). The v1 signature files are left out: the APK
is aligned and signed again afterwards.

Usage: python3 -I scripts/shrink_apk.py <patched.apk> <output.apk> <stock .apk or bundle> [--compress-libs]
"""
import collections
import io
import re
import sys
import zipfile

SIGNATURE = re.compile(r"META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC)|SIG-[^/]*)", re.IGNORECASE)


def compressed_files(apk):
    return {info.filename for info in apk.infolist() if info.compress_type != zipfile.ZIP_STORED}


def compressed_in_stock(path):
    """The files the stock app compresses: in the APK, or in the APKs of a bundle (.apkm)."""
    with zipfile.ZipFile(path) as stock:
        apks = [name for name in stock.namelist() if name.endswith(".apk")]
        if not apks:
            return compressed_files(stock)
        names = set()
        for name in apks:
            with zipfile.ZipFile(io.BytesIO(stock.read(name))) as apk:
                names |= compressed_files(apk)
        return names


def kind(name):
    if re.fullmatch(r"classes\d*\.dex", name):
        return "dex"
    return name.split("/")[0] if "/" in name else "other"


def main():
    args = [arg for arg in sys.argv[1:] if arg != "--compress-libs"]
    if len(args) != 3:
        sys.exit(__doc__)
    src, dst, stock = args
    compress_libs = "--compress-libs" in sys.argv
    compressed = compressed_in_stock(stock)
    sizes = collections.defaultdict(lambda: [0, 0])
    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w") as zout:
        for info in zin.infolist():
            name = info.filename
            sizes[kind(name)][0] += info.compress_size
            if SIGNATURE.fullmatch(name):
                continue
            library = name.startswith("lib/") and name.endswith(".so")
            stored = info.compress_type == zipfile.ZIP_STORED and (
                name == "resources.arsc" or not (name in compressed or (compress_libs and library)))
            entry = zipfile.ZipInfo(name, info.date_time)
            entry.external_attr = info.external_attr
            entry.compress_type = zipfile.ZIP_STORED if stored else zipfile.ZIP_DEFLATED
            zout.writestr(entry, zin.read(info), compresslevel=None if stored else 9)
    with zipfile.ZipFile(dst) as z:
        for info in z.infolist():
            sizes[kind(info.filename)][1] += info.compress_size
    for name, (before, after) in sorted(sizes.items(), key=lambda item: -item[1][0]):
        print(f"{name:12} {before / 1048576:8.2f} MB -> {after / 1048576:8.2f} MB")


if __name__ == "__main__":
    main()
