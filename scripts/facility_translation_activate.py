"""One-time API env_file activation. Check by default, never stage secrets or change images.

Run during a deployment freeze. For in-memory execution, load the reviewed
account_resume_transition module separately and call main(resume, argv).
"""
import argparse
import copy
import json
import os
import re
import sys


FILE = '.facility-translation.env'
ANCHOR = b'      - .review.env\n'
ENTRY = b'      - .facility-translation.env\n'
KEY = 'JUSO_ENGLISH_API_KEY'
FLAGS = {
    'FACILITY_TRANSLATION_ENABLED': 'true',
    'FACILITY_TRANSLATION_EXTERNAL_ENABLED': 'true',
    'FACILITY_TRANSLATION_DAILY_CALLS': '1200',
    'FACILITY_TRANSLATION_TOTAL_CALLS': '15000',
}


def require(condition):
    if not condition:
        raise ValueError('ACTIVATION_HELD')


def candidate(original):
    require(original.count(b'.review.env') == 1 and b'\n' + ANCHOR in original)
    require(FILE.encode() not in original)
    return original.replace(ANCHOR, ANCHOR + ENTRY, 1)


def staged_values(content):
    values = {}
    for line in content.decode('ascii').splitlines():
        match = re.fullmatch(r"([A-Z][A-Z0-9_]*)=(?:'([A-Za-z0-9_./+=%-]+)'|([A-Za-z0-9_./+=%-]+))", line)
        require(match and match[1] not in values)
        values[match[1]] = match[2] or match[3]
    require(set(values) == set(FLAGS) | {KEY})
    require(all(values[k] == v for k, v in FLAGS.items()) and values[KEY])
    return values


def validate_render(original, rendered, values):
    expected = copy.deepcopy(original)
    env = expected['services']['api']['environment']
    require(not env.keys() & values.keys())
    env.update(values)
    require(rendered == expected)


def activate(resume, args, progress):
    require(os.geteuid() == 1000 and sys.platform.startswith('linux'))
    commits = {'api': args.api_commit, 'batch': args.batch_commit}
    host = resume.Host('api')
    staged = host.root / FILE

    def render(content=None):
        if content is None:
            return json.loads(host.run(host.compose_command('config', '--format', 'json')))
        return json.loads(host.run(['docker', 'compose', '--project-directory', str(host.root),
                                    '-f', '-', 'config', '--format', 'json'], input=content.decode('utf-8')))

    def image_info(tag):
        return json.loads(host.run(['docker', 'image', 'inspect', tag]))[0]

    def read_envs():
        return {name: resume.read_owned(host.root / name, private=True)
                for name in ('.env', '.account-lifecycle.env', '.review.env')}

    progress['stage'] = 'lease'
    with host.context.maintenance_lease.acquire():
        progress['stage'] = 'services'
        original = host.capture()
        resume.validate_step(original, 'api', 'preserve', commits)
        runtime = resume.environment(original['api'])
        phase = resume.phase_of(runtime)
        require(runtime.get('GOOGLE_TRANSLATION_API_KEY', '').strip())
        require(runtime.get('WEB_CACHE_REVALIDATION_ENABLED') == 'true')
        host.healthy(original['api'])
        progress['stage'] = 'dependencies'
        ledger = host.check_dependencies(original, initial_transition=False)
        progress['stage'] = 'configuration'
        compose = resume.read_owned(host.compose)
        envs = read_envs()
        mounted = FILE.encode() in compose
        previous = compose.replace(ENTRY, b'', 1) if mounted else compose
        replacement = candidate(previous)
        require(not mounted or replacement == compose)
        rendered = render()
        api = rendered['services']['api']
        tag = original['api']['Config']['Image']
        require(api['image'] == tag and api.get('user') == '1000:1000')
        image = image_info(tag)
        require(image['Id'] == original['api']['Image'])
        effective = resume.environment(image) | api['environment']
        require({k: v for k, v in effective.items() if v is not None} == runtime)
        if not mounted:
            require(not runtime.keys() & (set(FLAGS) | {KEY}))
        progress['stage'] = 'staging'
        if not os.path.lexists(staged):
            require(not mounted and not args.apply)
            return 'NEEDS_STAGING', phase
        content = resume.read_owned(staged, private=True)
        values = staged_values(content)
        progress['stage'] = 'render'
        if mounted:
            validate_render(render(previous), rendered, values)
            require(all(runtime.get(k) == v for k, v in values.items()))
            return 'ALREADY_ACTIVE', phase
        target = render(replacement)
        validate_render(rendered, target, values)

        def unchanged(expected, rendered_config):
            require(resume.read_owned(host.compose) == expected)
            require(read_envs() == envs and image_info(tag)['Id'] == image['Id'])
            if expected == replacement:
                require(resume.read_owned(staged, private=True) == content)
            require(render() == rendered_config)

        def before():
            progress['stage'] = 'before'
            require(host.capture() == original)
            unchanged(compose, rendered)
            require(resume.read_owned(staged, private=True) == content and render(replacement) == target)

        def verify(active):
            progress['stage'] = 'verify' if active else 'rollback-verify'
            current = host.capture()
            resume.validate_step(current, 'api', 'preserve', commits)
            require(current['batch'] == original['batch'])
            require(current['api']['Image'] == image['Id'] and current['api']['Config']['Image'] == tag)
            actual = resume.environment(current['api'])
            require(actual == (runtime | values if active else runtime) and resume.phase_of(actual) == phase)
            unchanged(replacement if active else compose, target if active else rendered)
            host.healthy(current['api'])
            require(host.check_dependencies(current, initial_transition=False) == ledger)

        def restart():
            # apply_step invokes this callback again after restoring the original file on failure.
            rollback = resume.read_owned(host.compose) == compose
            progress['stage'] = 'rollback' if rollback else 'restart'
            unchanged(compose if rollback else replacement, rendered if rollback else target)
            host.restart()
            if rollback:
                verify(False)
                progress['stage'] = 'restored'

        if not args.apply:
            before()
            return 'PREFLIGHT_PASS', phase
        progress['stage'] = 'apply'
        resume.apply_step(host.compose, compose, replacement, before, restart, lambda: verify(True), private=False)
        return 'APPLIED', phase


class Parser(argparse.ArgumentParser):
    def error(self, message):
        raise ValueError('INVALID_ARGUMENTS')


def main(resume=None, argv=None):
    progress = {'stage': 'request'}
    try:
        parser = Parser(allow_abbrev=False)
        parser.add_argument('--api-commit', required=True)
        parser.add_argument('--batch-commit', required=True)
        parser.add_argument('--apply', action='store_true')
        args = parser.parse_args(argv)
        if resume is None:
            import account_resume_transition as resume
        outcome, phase = activate(resume, args, progress)
        print(json.dumps({'outcome': outcome, 'preservedPhase': phase, 'applied': outcome == 'APPLIED'}))
    except Exception:
        print(json.dumps({'outcome': 'HELD', 'stage': progress['stage'], 'detailsSuppressed': True}),
              file=sys.stderr)
        raise SystemExit(1) from None


if __name__ == '__main__':
    main()
