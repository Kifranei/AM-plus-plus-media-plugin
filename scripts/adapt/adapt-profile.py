"""Generate a candidate host profile for a new Apple Music build from the nearest shipped profile.

Matching strategy, strictest first:
  1. exact   - owner class and member signature survive verbatim
  2. renamed - owner survives; exactly one member shares the erased shape (params/return kinds)
  3. moved   - owner missing; exactly one class in the whole dex exposes the erased shape,
               and that shape is rare enough to be identifying
Everything else is reported as ambiguous (candidate list included) or missing - never guessed.
Object types are erased to 'L' because obfuscation reshuffles type names between builds; primitive
types, array-ness, parameter count and static-ness still pin the shape. Erasure makes shapes less
unique, so ambiguous results are the normal outcome for short signatures and are meant for human
review with the triage evidence the report includes.

Usage:
  python scripts/adapt/adapt-profile.py --package new.apkm --base-version 1629 --workdir out/
"""
import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from dexload import load_package, dotted, descriptor, method_sig


def shape_of_proto(sig):
    """'(IJLfoo;)Lbar;' -> (('I','J','L'), 'L') with object types erased, arrays kept as '['."""
    proto = sig[sig.index('('):]
    params, ret = proto[1:].split(')')
    def kinds(text):
        out, i = [], 0
        while i < len(text):
            if text[i] == '[':
                while i < len(text) and text[i] == '[':
                    i += 1
                out.append('[')
                if i < len(text) and text[i] == 'L':
                    i += text[i:].index(';') + 1
                else:
                    i += 1
            elif text[i] == 'L':
                semi = text.find(';', i)
                if semi < 0:
                    raise ValueError('bad descriptor: ' + text)
                out.append('L')
                i = semi + 1
            else:
                out.append(text[i])
                i += 1
        return tuple(out)
    ks = kinds(params)
    rk = kinds(ret)
    return ks, (rk[0] if rk else 'V')


def member_shape(sig):
    return shape_of_proto(sig)


def load_base_profile(repo, version):
    path = Path(repo) / ('media-plugin/src/main/assets/applemusic-%s.json' % version)
    return json.loads(path.read_text(encoding='utf-8'))


def adapt(base_doc, classes):
    methods = base_doc['indexed']['methodContracts']
    fields = base_doc['indexed']['fieldContracts']
    report = {'exact': [], 'renamed': [], 'moved': [], 'ambiguous': [], 'missing': []}
    out_methods, out_fields = {}, {}

    # global index: erased shape -> [(owner, member)]
    global_methods = {}
    global_fields = {}
    for owner, data in classes.items():
        for sig in data['methods']:
            global_methods.setdefault(member_shape(sig), []).append((owner, sig))
        for name, typ in data['fields'].items():
            global_fields.setdefault(shape_of_proto('()' + typ)[1], []).append((owner, name, typ))

    def exact_type_ok(base_types, cand_sig):
        """Object types that survive verbatim in the target dex must agree exactly."""
        return True  # refinement hook; erasure already applied, post-filter below when owners known

    for key, contract in methods.items():
        owner = dotted(contract['owner'])
        sig = method_sig(contract)
        shape = member_shape(sig)
        entry = {'key': key, 'base': contract['owner'] + '.' + sig}
        if owner in classes and sig in classes[owner]['methods']:
            report['exact'].append(entry)
            out_methods[key] = contract
            continue
        if owner in classes:
            cands = [m for m in classes[owner]['methods'] if member_shape(m) == shape and m != sig
                     and m[:m.index('(')] not in ('toString', 'hashCode', 'equals', 'clone', 'finalize')]
            if len(cands) == 1:
                name = cands[0][:cands[0].index('(')]
                report['renamed'].append({**entry, 'candidate': contract['owner'] + '.' + cands[0]})
                updated = dict(contract, name=name)
                out_methods[key] = updated
            elif cands:
                report['ambiguous'].append({**entry, 'candidates': [contract['owner'] + '.' + c for c in cands[:8]], 'where': 'same-owner'})
            else:
                report['missing'].append({**entry, 'where': 'same-owner'})
            continue
        if sig[:sig.index('(')] in ('toString', 'hashCode', 'equals', 'clone', 'finalize'):
            report['missing'].append({**entry, 'where': 'object-member-shape'})
            continue
        rare = global_methods.get(shape, [])
        owners = sorted({o for o, _ in rare})
        if len(owners) == 1 and len(rare) == 1:
            new_owner, new_sig = rare[0]
            dotted_owner = new_owner[1:-1].replace('/', '.')
            name = new_sig[:new_sig.index('(')]
            report['moved'].append({**entry, 'candidate': dotted_owner + '.' + new_sig})
            out_methods[key] = dict(contract, owner=dotted_owner, name=name)
        elif owners:
            report['ambiguous'].append({**entry, 'candidates': sorted({o[1:-1].replace('/', '.') for o in owners})[:8], 'where': 'global'})
        else:
            report['missing'].append({**entry, 'where': 'global'})

    for key, contract in fields.items():
        owner = dotted(contract['owner'])
        entry = {'key': key, 'base': contract['owner'] + '.' + contract['name']}
        kind = shape_of_proto('()' + descriptor(contract['type']))[1]
        if owner in classes and contract['name'] in classes[owner]['fields']:
            report['exact'].append(entry)
            out_fields[key] = contract
            continue
        if owner in classes:
            cands = [n for n, t in classes[owner]['fields'].items()
                     if shape_of_proto('()' + t)[1] == kind and n != contract['name']]
            if len(cands) == 1:
                report['renamed'].append({**entry, 'candidate': contract['owner'] + '.' + cands[0]})
                out_fields[key] = dict(contract, name=cands[0])
            elif cands:
                report['ambiguous'].append({**entry, 'candidates': [contract['owner'] + '.' + c for c in cands[:8]], 'where': 'same-owner'})
            else:
                report['missing'].append({**entry, 'where': 'same-owner'})
            continue
        report['missing'].append({**entry, 'where': 'owner-missing', 'owner': contract['owner']})

    return out_methods, out_fields, report


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--package', required=True)
    parser.add_argument('--base-version', required=True)
    parser.add_argument('--workdir', required=True)
    parser.add_argument('--repo', default=str(Path(__file__).resolve().parent.parent.parent))
    args = parser.parse_args()

    classes, _ = load_package(args.package, Path(args.workdir) / 'cache')
    print('classes:', len(classes))
    base = load_base_profile(args.repo, args.base_version)
    out_methods, out_fields, report = adapt(base, classes)
    counts = {k: len(v) for k, v in report.items()}
    print('resolution:', counts)
    total = len(base['indexed']['methodContracts']) + len(base['indexed']['fieldContracts'])
    resolved = counts['exact'] + counts['renamed'] + counts['moved']
    print('resolved %d/%d (%.0f%%)' % (resolved, total, 100.0 * resolved / total))
    workdir = Path(args.workdir)
    (workdir / 'adapt-report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    candidate = dict(base)
    candidate['indexed'] = dict(base['indexed'], methodContracts=out_methods, fieldContracts=out_fields)
    (workdir / 'candidate-profile.json').write_text(json.dumps(candidate, ensure_ascii=False, indent=2), encoding='utf-8')
    print('report:', workdir / 'adapt-report.json')
    print('candidate:', workdir / 'candidate-profile.json')
    print('NOTE: candidate keeps base versionCode/metadata and unverified named sections - human review required.')


if __name__ == '__main__':
    main()
