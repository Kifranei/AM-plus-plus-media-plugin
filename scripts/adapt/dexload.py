"""DEX index loader for host packages (.apk/.apks/.apkm), with caching.

Reuses the read-only parser in scripts/verify-host-profile.py. The index maps
class descriptors ('Lfoo/Bar;') to {'super': ..., 'methods': {(name, proto)}, 'fields': {name: type}}.
"""
import hashlib
import importlib.util
import io
import pickle
import zipfile
from pathlib import Path

_spec = importlib.util.spec_from_file_location(
    'vhp', Path(__file__).resolve().parent.parent / 'verify-host-profile.py')
vhp = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(vhp)


def load_package(package_path, cache_dir):
    """Return (classes, version_code) for the base APK inside the given package."""
    package_path = Path(package_path)
    cache_dir = Path(cache_dir)
    cache_dir.mkdir(parents=True, exist_ok=True)
    key = hashlib.sha256((str(package_path) + str(package_path.stat().st_mtime)).encode()).hexdigest()[:16]
    cache = cache_dir / ('dexindex-%s.pkl' % key)
    if cache.exists():
        with open(cache, 'rb') as fh:
            return pickle.load(fh)
    classes = {}
    with zipfile.ZipFile(package_path) as package:
        names = package.namelist()
        if any(n.endswith('.apk') for n in names):
            base = next(n for n in names if n.endswith('.apk') and 'config' not in n)
            apks = [base] + [n for n in names if n.endswith('.apk') and n != base]
            opened = [(n, zipfile.ZipFile(io.BytesIO(package.read(n)))) for n in apks]
        else:
            opened = [(package_path.name, package)]
        for apk_name, apk in opened:
            for name in apk.namelist():
                if name.endswith('.dex'):
                    classes.update(vhp.dex_classes(apk.read(name)))
    version_code = None
    result = (classes, version_code)
    with open(cache, 'wb') as fh:
        pickle.dump(result, fh)
    return result


def dotted(name):
    return 'L' + name.replace('.', '/') + ';'


def descriptor(name):
    primitive = {'void': 'V', 'int': 'I', 'long': 'J', 'float': 'F', 'boolean': 'Z',
                 'double': 'D', 'byte': 'B', 'short': 'S', 'char': 'C'}
    return primitive.get(name, name.replace('.', '/') if name.startswith('[') else dotted(name))


def method_sig(contract):
    return (contract['name'] + '(' + ''.join(map(descriptor, contract['parameters'])) + ')'
            + descriptor(contract['returns']))
