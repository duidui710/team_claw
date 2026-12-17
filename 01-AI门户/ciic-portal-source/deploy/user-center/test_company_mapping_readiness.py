"""Structural review tests. Fixture references never authorize real company mapping."""
import copy
import importlib.util
from pathlib import Path
import unittest

spec=importlib.util.spec_from_file_location('company_mapping_readiness',Path(__file__).with_name('company-mapping-readiness.py'))
tool=importlib.util.module_from_spec(spec);spec.loader.exec_module(tool)


class CompanyMappingReadinessTest(unittest.TestCase):
    def setUp(self):
        self.center='11111111-2222-4333-8444-555555555555';self.instance='isolated-fixture'
        self.snapshot={'users':[{'id':'42','username':'legacy','nickname':'Old user','role':'user','enabled':True,'deleted':'0'}],
                       'workspaces':[{'id':'51','slug':'legacy-space','owner_id':'42','deleted':'0'}],
                       'memberships':[{'id':'61','workspace_id':'51','user_id':'42','role':'OWNER','deleted':'0'}],
                       'mappings':[]}
        self.review=tool.draft(self.snapshot,self.instance)
        self.review.update(reviewer='TEST FIXTURE ONLY',approvalReference='TEST FIXTURE NOT AN APPROVAL')
        self.review['mappings'][0].update(centerUserId=self.center,companyEvidenceReference='TEST FIXTURE NO COMPANY EVIDENCE')

    def codes(self,document=None,snapshot=None):
        return {item['code'] for item in tool.review(self.review if document is None else document,self.snapshot if snapshot is None else snapshot,self.instance)}

    def test_complete_explicit_ids_pass_only_structural_review(self):
        self.assertEqual(set(),self.codes())
        self.assertNotIn('formalMappingReady',self.review)

    def test_generated_draft_has_no_invented_company_identity_or_approval(self):
        value=tool.draft(self.snapshot,self.instance)
        self.assertIsNone(value['reviewer']);self.assertIsNone(value['approvalReference'])
        self.assertIsNone(value['mappings'][0]['centerUserId'])
        self.assertIn('canonical_center_uuid_required',self.codes(value))

    def test_name_or_email_cannot_replace_explicit_center_uuid(self):
        for value in ['legacy','legacy@example.invalid',None,'11111111-2222-4333-8444-55555555555']:
            with self.subTest(value=value):
                doc=copy.deepcopy(self.review);doc['mappings'][0]['centerUserId']=value
                self.assertIn('canonical_center_uuid_required',self.codes(doc))
        doc=copy.deepcopy(self.review);doc['mappings'][0]['email']='legacy@example.invalid'
        self.assertIn('unexpected_or_missing_mapping_fields',self.codes(doc))

    def test_duplicate_local_or_center_ownership_is_rejected(self):
        doc=copy.deepcopy(self.review);doc['mappings'].append(copy.deepcopy(doc['mappings'][0]))
        self.assertTrue({'duplicate_portal_user_id','duplicate_center_user_id'}<=self.codes(doc))

    def test_wrong_instance_and_stale_global_snapshot_are_rejected(self):
        doc=copy.deepcopy(self.review);doc.update(portalInstanceId='another-instance',portalSnapshotSha256='0'*64)
        self.assertTrue({'portal_instance_mismatch','portal_snapshot_changed'}<=self.codes(doc))

    def test_role_and_workspace_changes_invalidate_per_user_baseline(self):
        for section,field,value in [('users','role','admin'),('users','username','renamed'),('memberships','role','VIEWER'),('workspaces','owner_id','99')]:
            with self.subTest(section=section,field=field):
                snapshot=copy.deepcopy(self.snapshot);snapshot[section][0][field]=value
                doc=copy.deepcopy(self.review);doc['portalSnapshotSha256']=tool.digest(snapshot)
                self.assertIn('portal_identity_baseline_changed',self.codes(doc,snapshot))

    def test_disabled_local_user_is_not_silently_enabled(self):
        snapshot=copy.deepcopy(self.snapshot);snapshot['users'][0]['enabled']=False
        self.assertIn('disabled_local_user_cannot_be_admitted',self.codes(snapshot=snapshot))
        self.assertFalse(tool.draft(snapshot,self.instance)['mappings'][0]['admitted'])

    def test_deleted_workspace_or_membership_is_rejected(self):
        for section in ['memberships','workspaces']:
            with self.subTest(section=section):
                snapshot=copy.deepcopy(self.snapshot);snapshot[section][0]['deleted']='1'
                self.assertIn('active_workspace_membership_missing',self.codes(snapshot=snapshot))

    def test_existing_mapping_is_never_automatically_reassigned(self):
        snapshot=copy.deepcopy(self.snapshot);snapshot['mappings']=[{'center_user_id':'99999999-2222-4333-8444-555555555555','user_id':'42','admitted':True,'initialized':True}]
        self.assertIn('existing_mapping_conflict',self.codes(snapshot=snapshot))

    def test_existing_uninitialized_mapping_and_admission_change_need_review(self):
        snapshot=copy.deepcopy(self.snapshot);snapshot['mappings']=[{'center_user_id':self.center,'user_id':'42','admitted':False,'initialized':False}]
        self.assertIn('existing_mapping_state_requires_separate_review',self.codes(snapshot=snapshot))

    def test_string_boolean_and_unreviewed_rows_are_rejected(self):
        doc=copy.deepcopy(self.review);doc['mappings'][0].update(admitted='false',companyEvidenceReference='')
        self.assertTrue({'explicit_admitted_boolean_required','company_evidence_reference_required'}<=self.codes(doc))


if __name__=='__main__':unittest.main()
