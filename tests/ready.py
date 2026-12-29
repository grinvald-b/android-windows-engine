#!/usr/bin/env python3
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Says what is ready for daily use, by what the tests of this run really wrote.

ready.py <ready.txt> <folder with a log for each job> [<report.md>]
ready.py --fetch <folder>   gets the logs of this run (GITHUB_REPOSITORY, GITHUB_RUN_ID, GITHUB_TOKEN)
"""
import json
import os
import re
import sys
import urllib.error
import urllib.request

FULL, PART, NOT, FAILED = 'עובד במלואו', 'עובד חלקית', 'טרם נבדק', 'נכשל'


class NoAuthElsewhere(urllib.request.HTTPRedirectHandler):
    """The logs are on another server, which has nothing to do with the token."""
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        new = super().redirect_request(req, fp, code, msg, headers, newurl)
        if new:
            new.headers.pop('Authorization', None)
            new.unredirected_hdrs.pop('Authorization', None)
        return new


def get(path):
    request = urllib.request.Request(os.environ.get('GITHUB_API_URL', 'https://api.github.com') + path)
    request.add_header('Authorization', 'Bearer ' + os.environ['GITHUB_TOKEN'])
    with urllib.request.build_opener(NoAuthElsewhere).open(request, timeout=120) as answer:
        return answer.read()


def short(name):
    """'windows (phone)' is 'phone'."""
    inside = re.fullmatch(r'\w+ \((.+)\)', name)
    return inside[1] if inside else name


def fetch(folder):
    os.makedirs(folder, exist_ok=True)
    run = f"/repos/{os.environ['GITHUB_REPOSITORY']}/actions/runs/{os.environ['GITHUB_RUN_ID']}/jobs?per_page=100&page="
    page = 1
    while True:
        jobs = json.loads(get(run + str(page)))['jobs']
        for job in jobs:
            if job['status'] != 'completed':
                continue
            try:
                text = get(f"/repos/{os.environ['GITHUB_REPOSITORY']}/actions/jobs/{job['id']}/logs").decode('utf-8', 'replace')
            except urllib.error.HTTPError as e:
                print(f"no log of {job['name']}: {e}")  # (one that was skipped has none)
                continue
            with open(os.path.join(folder, short(job['name']) + '.txt'), 'w', encoding='utf-8') as out:
                out.writelines(re.sub(r'^\S+Z ', '', line) + '\n' for line in text.split('\n'))
        if len(jobs) < 100:
            return
        page += 1


def read(path):
    """[(area, [(what, [(job, pattern)], missing)])]"""
    areas = []
    for number, line in enumerate(open(path, encoding='utf-8'), 1):
        line = line.strip()
        if line.startswith('## '):
            areas.append((line[3:], []))
        elif line and not line.startswith('#'):
            parts = [p.strip() for p in line.split(' |')]
            if len(parts) != 3:
                raise SystemExit(f'{path}:{number}: not three parts')
            proofs = [tuple(p.strip().split(': ', 1)) for p in parts[1].split(' ;; ') if p.strip()]
            if any(len(p) != 2 for p in proofs):
                raise SystemExit(f'{path}:{number}: a proof without a job')
            areas[-1][1].append((parts[0], proofs, parts[2]))
    return areas


def whole(logs):
    """The parts of one test, use-1 and use-2, are also read as one: use."""
    for name in sorted(logs):
        part = re.fullmatch(r'(.+)-\d+', name)
        if part:
            logs[part[1]] = logs.get(part[1], '') + logs[name] + '\n'
    return logs


def judge(proofs, missing, logs):
    if not proofs:
        return NOT, missing
    lost = [f'{job}: {pattern}' for job, pattern in proofs if job in logs and not re.search('(?m)^' + pattern, logs[job])]
    if lost:
        return FAILED, ' ;; '.join(lost)
    absent = sorted({job for job, _ in proofs if job not in logs})
    if absent:
        return NOT, 'לא רצה: ' + ', '.join(absent)
    return (PART, missing) if missing else (FULL, '')


def main():
    if sys.argv[1] == '--fetch':
        return fetch(sys.argv[2])
    logs = {name[:-4]: open(os.path.join(sys.argv[2], name), encoding='utf-8').read()
            for name in os.listdir(sys.argv[2]) if name.endswith('.txt')}
    whole(logs)
    count, report = {FULL: 0, PART: 0, NOT: 0, FAILED: 0}, []
    for area, things in read(sys.argv[1]):
        report += ['', '## ' + area, '', '| מה | מצב | מה חסר |', '| --- | --- | --- |']
        for what, proofs, missing in things:
            state, why = judge(proofs, missing, logs)
            count[state] += 1
            report.append(f"| {what} | {state} | {why.replace('|', chr(92) + '|')} |")
    all_of = sum(count.values())
    head = ['# מוכנות לשימוש יומיומי', '', f"גרסה {os.environ.get('GITHUB_SHA', '')[:7]}. " + ', '.join(f'{state}: {n} מתוך {all_of}' for state, n in count.items()) + '.']
    text = '\n'.join(head + report) + '\n'
    print(text)
    if len(sys.argv) > 3:
        with open(sys.argv[3], 'a', encoding='utf-8') as out:
            out.write(text)
    return 1 if count[FAILED] else 0


def itself():
    """The judgement: a proof that is there, one that is not, a job that did not run, and nothing at all."""
    logs = {'a': 'x\nPASS  one\n', 'b': 'FAIL  two\n'}
    assert judge([('a', 'PASS  one')], '', logs) == (FULL, '')
    assert judge([('a', 'PASS  one')], 'more', logs) == (PART, 'more')
    assert judge([('a', 'PASS  one'), ('b', 'PASS  two')], '', logs)[0] == FAILED
    assert judge([('c', 'PASS  one')], '', logs)[0] == NOT
    assert judge([('c', 'PASS  one'), ('b', 'PASS  two')], '', logs)[0] == FAILED
    assert judge([], '', logs) == (NOT, '')
    assert whole({'use-1': 'a', 'use-2': 'b', 'more1': 'c'}) == {'use-1': 'a', 'use-2': 'b', 'more1': 'c', 'use': 'a\nb\n'}
    assert short('windows (phone)') == 'phone' and short('setup') == 'setup'


if __name__ == '__main__':
    itself()
    sys.exit(main())
