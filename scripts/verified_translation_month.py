"""Manual monthly allocation for the verified N100 API using fresh evidence.
The operator must verify exclusive Basic v2 use and the complete billing account scope.
Without --apply this command only reads the ledger. No network requests to providers.
"""
import argparse
from datetime import datetime, timezone, timedelta
import json
import re
import subprocess
import sys
from zoneinfo import ZoneInfo

PT = ZoneInfo("America/Los_Angeles")
PROJECT = "project-a89d2fb9-4c1a-4a14-98c"
EXPECTED_PROJECTS = frozenset((PROJECT, "geupddong-mobile-maps", "parkinggood-integrity"))
MAX_CHARS = 450_000
MAX_CALLS = 15_000
DAILY = 15_000


class Hold(Exception):
    pass


def require(ok, reason):
    if not ok:
        raise Hold(reason)


def period(now):
    local = now.astimezone(PT)
    day = local.date()
    month = day.strftime("%Y-%m")
    require(month == now.astimezone(timezone.utc).strftime("%Y-%m")
            and day == (local - timedelta(minutes=10)).date()
            and day == (local + timedelta(minutes=10)).date()
            and month == (now.astimezone(timezone.utc) + timedelta(minutes=10)).strftime("%Y-%m"),
            "clock-boundary")
    return month, day.isoformat()


def validate(evidence, now):
    month, day = period(now)
    require(month >= "2027-01", "not-before-january")
    require(type(evidence) is dict and evidence.get("pacific_day") == day, "wrong-period")
    checked = evidence.get("checked_utc")
    require(type(checked) is str and re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ", checked), "timestamp")
    observation = datetime.strptime(checked, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    require(0 <= (now-observation).total_seconds() < 600 and observation.astimezone(PT).date().isoformat() == day,
            "stale-observation")
    require(evidence.get("scope_confirmed") is True and evidence.get("exclusive_nmt") is True
            and evidence.get("exclusive_basic_v2") is True and evidence.get("billing_active") is True
            and type(evidence.get("credit_chars")) is int and evidence["credit_chars"] == 500_000
            and type(evidence.get("provider_daily_cap")) is int and evidence["provider_daily_cap"] == DAILY,
            "unverified-scope-or-price")
    items = evidence.get("projects")
    count = evidence.get("billing_project_count")
    require(type(items) is list and type(count) is int and count == len(items) and count > 0,
            "incomplete-project-list")
    ids = set()
    used = today = 0
    for p in items:
        require(type(p) is dict, "project")
        pid = p.get("id")
        require(type(pid) is str and re.fullmatch("[a-z][a-z0-9-]{4,61}[a-z0-9]",pid)
                and pid not in ids, "duplicate-or-invalid-project")
        ids.add(pid)
        require(p.get("translation_enabled") is (pid == PROJECT), "unbounded-project")
        m, d = p.get("month_chars"), p.get("day_chars")
        require(type(m) is int and type(d) is int and 0 <= d <= m, "unknown-usage")
        require(pid == PROJECT or m == 0, "shared-use")
        used += m
        today += d
    require(ids == EXPECTED_PROJECTS, "unexpected-project-list")
    require(used < MAX_CHARS and today < DAILY, "no-verified-balance")
    # Even a full 31-day month at the supplier hard cap must fit with prior other use.
    require(used + 31*DAILY <= 500_000, "unsafe-exposure")
    baseline = evidence.get("lifetime_calls")
    require(type(baseline) is int and 0 <= baseline < 10**15, "counter")
    return month, day, used, today, baseline, observation.strftime("%Y-%m-%d %H:%M:%S")


def issue_sql(evidence, now):
    month, day, used, today, baseline, checked = validate(evidence, now)
    # Only normalized dates and integers enter SQL. Existing allocations (including zero)
    # or a missing counter stop both inserts. SQL errors abort the batch without COMMIT.
    return f"""
SET SESSION innodb_lock_wait_timeout=4;
START TRANSACTION;
SELECT total_calls INTO @calls FROM facility_translation_usage WHERE id=1 FOR UPDATE;
INSERT INTO translation_nmt_allowance(budget_month,allocation,reserved,budget_day,day_reserved)
 SELECT '{month}',{MAX_CHARS},{used},'{day}',{today} FROM DUAL
 WHERE @calls={baseline}
   AND TIMESTAMPDIFF(SECOND,'{checked}',UTC_TIMESTAMP()) BETWEEN 0 AND 599
   AND DATE_FORMAT(UTC_DATE(),'%Y-%m')='{month}'
   AND EXISTS (SELECT 1 FROM facility_translation_usage WHERE id=1
               AND budget_day<=UTC_DATE() AND (budget_day<'{month}-01' OR total_calls=0))
   AND NOT EXISTS (SELECT 1 FROM translation_nmt_allowance WHERE budget_month>='{month}')
   AND NOT EXISTS (SELECT 1 FROM translation_month_control WHERE budget_month>='{month}');
SET @issued=ROW_COUNT();
INSERT INTO translation_month_control(budget_month,call_start,call_limit,character_limit,approved_at)
 SELECT '{month}',@calls,{MAX_CALLS},{MAX_CHARS},UTC_TIMESTAMP(6) FROM DUAL WHERE @issued=1;
COMMIT;
SELECT IF(@issued=1,'ALLOCATED','HELD');
"""


def status_sql(now):
    month, _ = period(now)
    return f"""
START TRANSACTION READ ONLY;
SELECT '{month}',u.total_calls,u.budget_day,u.day_calls,
       a.allocation,a.reserved,a.budget_day,a.day_reserved,m.call_start,m.call_limit,m.character_limit,
       (SELECT COUNT(*) FROM facility_translation_queue WHERE state IN ('READY','WAITING')),
       (SELECT COUNT(*) FROM facility_translation_queue WHERE state='REVIEW')
FROM facility_translation_usage u
LEFT JOIN translation_nmt_allowance a ON a.budget_month='{month}'
LEFT JOIN translation_month_control m ON m.budget_month=a.budget_month WHERE u.id=1;
ROLLBACK;
"""


def mysql(sql):
    # The initialized database can differ from the original MySQL bootstrap settings.
    # Use only the current API login on this host. Never put a password on the command line.
    info = subprocess.run(['docker','inspect','--format','{{json .Config.Env}}','toilet-api'],
                          capture_output=True, text=True, timeout=10, check=True)
    config = dict(kv.split('=',1) for kv in json.loads(info.stdout) if '=' in kv)
    user, password = config['SPRING_DB_USERNAME'], config['SPRING_DB_PASSWORD']
    require(config['SPRING_DB_URL'].split('?')[0]=='jdbc:mysql://toilet-mysql:3306/toilet_db'
            and re.fullmatch('[A-Za-z0-9_]+',user) and user != 'root'
            and password and not any(c in password for c in '\r\n\0'), 'unexpected-db')
    cmd = ['docker','exec','-i','toilet-mysql','sh','-ec',
           'IFS= read -r MYSQL_PWD; export MYSQL_PWD; exec mysql --no-defaults -u "$1" '
           '--protocol=socket --batch --skip-column-names toilet_db','sh',user]
    result = subprocess.run(cmd,input=password+'\n'+sql,capture_output=True,text=True,timeout=20)
    require(result.returncode == 0 and result.stdout.strip(), "database-check-required")
    return result.stdout.strip()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--apply', action='store_true', help='Read a verified evidence object on stdin')
    args = parser.parse_args()
    try:
        now = datetime.now(timezone.utc)
        if args.apply:
            evidence = json.loads(sys.stdin.read(16384))
            result = mysql(issue_sql(evidence,now))
            require(result == 'ALLOCATED','not-issued-check-existing-ledger')
            print(result)
        print("period lifetime_calls utc_day calls_today allocation used pt_day chars_today start limit ceiling pending review")
        print(mysql(status_sql(now)))
        return 0
    except Hold as error:
        print('HELD',error)
    except Exception as error:
        print('HELD',type(error).__name__)
    return 2


if __name__ == '__main__':
    sys.exit(main())
