import unittest
from identity import evaluate, APP, ALPHA_CERT, ALPHA_SHA

class IdentityTest(unittest.TestCase):
    def setUp(self):
        self.alpha = dict(package=APP, versionCode=1, sha256=ALPHA_SHA, signer=ALPHA_CERT, debuggable=True)
        self.rc = dict(package=APP, versionCode=2, sha256='f'*64, signer=ALPHA_CERT, debuggable=False)
        self.old = dict(self.alpha, sha256='d'*64, signer='e'*64)
        self.new = dict(self.rc, signer=self.old['signer'], debuggable=True)
    def test_eligible_release(self): self.assertEqual([], evaluate(self.alpha, self.rc, 'release'))
    def test_only_expected_baseline(self): self.assertTrue(evaluate(dict(self.alpha, sha256='a'*64), self.rc, 'release'))
    def test_debug_blocked(self): self.assertTrue(evaluate(self.alpha, dict(self.rc, debuggable=True), 'release'))
    def test_cert_mismatch(self): self.assertTrue(evaluate(self.alpha, dict(self.rc, signer='0'*64), 'release'))
    def test_equal_version(self): self.assertTrue(evaluate(self.alpha, dict(self.rc, versionCode=1), 'release'))
    def test_downgrade(self): self.assertTrue(evaluate(self.alpha, dict(self.rc, versionCode=0), 'release'))
    def test_new_id(self): self.assertTrue(evaluate(self.alpha, dict(self.rc, package='other'), 'release'))
    def test_same(self): self.assertTrue(evaluate(self.rc, self.rc, 'release'))
    def test_fixture_pair(self): self.assertEqual([], evaluate(self.old, self.new, 'emulator'))
    def test_fixture_not_release(self): self.assertTrue(evaluate(self.old, self.new, 'release'))
    def test_no_official_fixture(self): self.assertTrue(evaluate(self.alpha, self.new, 'emulator'))
    def test_expected_published_negative(self): self.assertEqual([],evaluate(self.alpha,self.new,'reject-published'))
    def test_negative_not_compatible(self): self.assertTrue(evaluate(self.alpha,self.new,'release'))
    def test_negative_must_use_signed_public_bytes(self): self.assertTrue(evaluate(self.old,self.new,'reject-published'))
    def test_negative_requires_wrong_cert(self): self.assertTrue(evaluate(self.alpha,dict(self.new,signer=ALPHA_CERT),'reject-published'))
    def test_negative_requires_higher_version(self): self.assertTrue(evaluate(self.alpha,dict(self.new,versionCode=1),'reject-published'))
    def test_no_unsigned_mode(self): self.assertRaises(ValueError,evaluate,self.old,self.new,'other')
if __name__ == '__main__': unittest.main()
