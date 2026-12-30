import os
from pathlib import Path
import subprocess
import unittest
from datetime import datetime, timezone, timedelta
from verified_translation_month import Hold, PROJECT, issue_sql, validate

NOW=datetime(2027,1,1,8,15,tzinfo=timezone.utc)


def sample():
    return dict(pacific_day="2027-01-01",checked_utc="2027-01-01T08:14:00Z",
                scope_confirmed=True,exclusive_nmt=True,exclusive_basic_v2=True,billing_active=True,
                credit_chars=500000,provider_daily_cap=15000,billing_project_count=3,lifetime_calls=2190,
                projects=[dict(id=PROJECT,translation_enabled=True,month_chars=20,day_chars=20),
                          dict(id="geupddong-mobile-maps",translation_enabled=False,month_chars=0,day_chars=0),
                          dict(id="parkinggood-integrity",translation_enabled=False,month_chars=0,day_chars=0)])


class EvidenceTest(unittest.TestCase):
    def test_caps_are_inclusive(self):
        self.assertEqual(validate(sample(),NOW)[2:5], (20,20,2190))
        grant = issue_sql(sample(),NOW)
        self.assertIn("SELECT '2027-01',450000,20,'2027-01-01',20",grant)
        self.assertIn("SELECT '2027-01',@calls,15000,450000",grant)
        self.assertNotIn("ON DUPLICATE",grant.upper())

    def test_preexisting_usage_keeps_whole_month_exposure_check(self):
        now = datetime(2027,1,5,8,15,tzinfo=timezone.utc)
        e = sample() | dict(pacific_day="2027-01-05",checked_utc="2027-01-05T08:14:00Z")
        e["projects"][0].update(month_chars=35000,day_chars=14999)
        self.assertEqual(validate(e,now)[2:4], (35000,14999))
        e["projects"][0].update(month_chars=35001)
        with self.assertRaisesRegex(Hold, "unsafe-exposure"):
            validate(e,now)
        for month,day in [(450000,0),(35000,15000)]:
            e["projects"][0].update(month_chars=month,day_chars=day)
            with self.assertRaisesRegex(Hold, "no-verified-balance"):
                validate(e,now)

    def test_no_inferred_zero_or_unbounded_projects(self):
        for k in sample():
            e=sample()
            del e[k]
            with self.subTest(k=k),self.assertRaises(Hold): validate(e,NOW)
        for patch in [dict(translation_enabled=True),dict(month_chars=None),dict(day_chars=False),
                      dict(month_chars=1),dict(id=PROJECT),dict(id="other-project"),dict(day_chars=2,month_chars=1)]:
            e=sample()
            e["projects"][1].update(patch)
            with self.subTest(patch=patch),self.assertRaises(Hold): validate(e,NOW)

    def test_closed_on_price_quota_or_scope_change(self):
        for patch in [dict(provider_daily_cap=100000),dict(billing_project_count=2),dict(exclusive_nmt=False),
                      dict(exclusive_basic_v2=False),dict(exclusive_basic_v2=1),dict(credit_chars=500000.0),
                      dict(billing_project_count=1,projects=sample()["projects"][:1]),
                      dict(credit_chars=0),dict(scope_confirmed=False),dict(lifetime_calls=-1),
                      dict(billing_active=False)]:
            with self.subTest(patch=patch),self.assertRaises(Hold): validate(sample()|patch,NOW)

    def test_time_and_replay(self):
        for delta in [-480,-10,-2,10,1440]:
            with self.subTest(delta=delta),self.assertRaises(Hold):
                validate(sample(),NOW+timedelta(minutes=delta))
        e=sample()|dict(pacific_day='2027-07-01',checked_utc='2027-07-01T07:14:00Z')
        validate(e,datetime(2027,7,1,7,15,tzinfo=timezone.utc))


@unittest.skipUnless(os.environ.get("ACCOUNT_RETENTION_MYSQL_MARKER"),"isolated local MySQL only")
class GrantDBTest(unittest.TestCase):
    def test_atomic_grant(self):
        marker=os.environ["ACCOUNT_RETENTION_MYSQL_MARKER"]
        port=int(os.environ["ACCOUNT_RETENTION_MYSQL_PORT"])
        self.assertTrue(len(marker)==10 and set(marker)<=set("0123456789abcdef") and port>=1024 and port!=3306)
        def run(sql,check=True):
            proc=subprocess.run([os.environ["TEST_MYSQL_BIN"],"--no-defaults","-uroot","-h127.0.0.1",
                               "--protocol=tcp","-P"+str(port),"-N","-B","--raw"],input=sql,capture_output=True,
                               text=True,timeout=10,check=check)
            return proc.stdout.strip() if check else proc.returncode
        self.assertEqual(marker,run("SELECT marker FROM account_retention_fixture_guard.fixture_guard;"))
        self.assertIn("/account-retention-mysql-"+marker+"/data/",run("SELECT @@datadir;").replace(chr(92),"/"))
        init="USE account_retention_fixture_guard;SET time_zone='+00:00';SET TIMESTAMP="+str(int(NOW.timestamp()))+";"
        path=Path(__file__).resolve().parents[1]/'src/main/resources/db/migration'
        run(init+next(path.glob("V57__*.sql")).read_text(encoding='utf8')+
            next(path.glob("V59__*.sql")).read_text(encoding='utf8')+
            "CREATE TABLE facility_translation_usage(id int primary key,total_calls bigint,budget_day date);"
            "INSERT INTO facility_translation_usage VALUES(1,2190,'2026-12-30');")
        sql=issue_sql(sample(),NOW)
        # A v59-only host must roll back the larger grant, including the allowance.
        self.assertNotEqual(0,run(init+sql,False))
        self.assertEqual("0",run(init+"SELECT COUNT(*) FROM translation_nmt_allowance;"))
        run(init+next(path.glob("V60__*.sql")).read_text(encoding='utf8'))
        self.assertEqual("HELD",run(init+issue_sql(sample()|dict(lifetime_calls=2),NOW)))
        self.assertEqual("ALLOCATED",run(init+sql))
        self.assertEqual("HELD",run(init+sql))
        self.assertEqual("450000\t20\t20\t2190\t15000\t450000",run(init+"SELECT allocation,reserved,day_reserved,call_start,call_limit,character_limit FROM translation_nmt_allowance JOIN translation_month_control USING(budget_month);"))
        for column, value in [("call_limit",15001),("character_limit",450001)]:
            self.assertNotEqual(0,run(init+f"UPDATE translation_month_control SET {column}={value};", False))
        self.assertEqual("HELD",run(init+"UPDATE translation_nmt_allowance SET allocation=0;"+sql))
        self.assertEqual("0",run(init+"SELECT allocation FROM translation_nmt_allowance;"))
        run(init+"DELETE FROM translation_month_control;DELETE FROM translation_nmt_allowance;"
            "CREATE TRIGGER fail_grant BEFORE INSERT ON translation_month_control FOR EACH ROW SIGNAL SQLSTATE '45000';")
        self.assertNotEqual(0,run(init+sql,False))
        self.assertEqual("0",run(init+"SELECT COUNT(*) FROM translation_nmt_allowance;"))


if __name__=="__main__":unittest.main()
