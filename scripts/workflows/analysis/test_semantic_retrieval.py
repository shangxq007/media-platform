"""Bounded tests for immutable semantic indexing and one-shot dynamic retrieval."""
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest

HERE=Path(__file__).resolve().parent
sys.path.insert(0,str(HERE))
import publish_semantic_index
import query_semantic_index
import semantic_intervals
import local_clip_encoder


def model_profiles():
    return {
        "image":{"revision":"image-r1","weights":{"image.bin":"1"*64}},
        "text":{"revision":"text-r1","weights":{"text.bin":"2"*64}},
    }


def index_inputs():
    source={"artifactId":"artifact-1","contentDigest":"4"*64,"streamId":"video-1"}
    models=model_profiles()
    grant={"enabled":True,"project":"project-1","expiresAt":"2099-01-01T00:00:00Z","maxFrames":24,"queries":["frozen prompt"],
           "models":{key:{**value,"directory":"/authorized/offline"} for key,value in models.items()},
           "sources":[{"artifactId":"analysis-1","contentDigest":"4"*64,"streamIndex":0,
                       "sampleOrdinals":[0],"commonOrigin":"0/1"}]}
    catalog={"tenant":"tenant-1","project":"project-1","analysisProject":"project-1",
             "bindings":[{"analysisArtifact":"analysis-1","streamIndex":0,"source":source}]}
    result={"project":"project-1","method":"multilingual-clip-cosine.v1",
            "models":{key:value["revision"] for key,value in models.items()},"modelWeights":models,
            "observations":[{"artifactId":"analysis-1","contentDigest":"4"*64,"streamIndex":0,
                             "ordinal":0,"commonOrigin":"0/1","pts":"0","timeBase":"1/24",
                             "units":"1","start":"0/1","end":"1/24","rgbSha256":"5"*64}],
            "imageEmbeddings":[[1.0,0.0]],"preprocessing":"pinned-test-preprocessing"}
    return source,grant,catalog,result


class SemanticRetrievalTest(unittest.TestCase):
    def test_local_embedding_profiles_pin_weights_and_multilingual_preprocessing(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            weight=root/"nested"/"weights.safetensors"
            weight.parent.mkdir()
            weight.write_bytes(b"approved local weight")
            profile={"directory":str(root),"weights":{"nested/weights.safetensors":hashlib.sha256(weight.read_bytes()).hexdigest()}}
            self.assertEqual(root,local_clip_encoder.verify_weights(profile))
            profile["weights"]["nested/weights.safetensors"]="0"*64
            with self.assertRaises(PermissionError):local_clip_encoder.verify_weights(profile)
            profile["weights"]={"../outside.safetensors":"0"*64}
            with self.assertRaises(PermissionError):local_clip_encoder.verify_weights(profile)

        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            (root/"1_Pooling").mkdir();(root/"2_Dense").mkdir()
            (root/"sentence_bert_config.json").write_text(json.dumps({"max_seq_length":128,"do_lower_case":False}))
            (root/"1_Pooling/config.json").write_text(json.dumps({"pooling_mode_mean_tokens":True,
                "pooling_mode_cls_token":False,"pooling_mode_max_tokens":False,
                "pooling_mode_mean_sqrt_len_tokens":False}))
            (root/"2_Dense/config.json").write_text(json.dumps({"in_features":768,"out_features":512,"bias":False,
                "activation_function":"torch.nn.modules.linear.Identity"}))
            self.assertEqual(128,local_clip_encoder._text_pipeline(root)["max_seq_length"])
            (root/"2_Dense/config.json").write_text(json.dumps({"in_features":768,"out_features":256,"bias":False,
                "activation_function":"torch.nn.modules.linear.Identity"}))
            with self.assertRaises(ValueError):local_clip_encoder._text_pipeline(root)

    def test_frame_and_prompt_limits_are_enforced_before_any_model_call(self):
        with self.assertRaises(ValueError):
            semantic_intervals.frames({"maxFrames":25})
        source,grant,catalog,result=index_inputs()
        grant["maxFrames"]=25
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(ValueError):
                publish_semantic_index.install(result,grant,catalog,directory)
        source,grant,catalog,result=index_inputs()
        grant["queries"]=[f"prompt {i}" for i in range(7)]
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(ValueError):
                publish_semantic_index.install(result,grant,catalog,directory)

    def test_publishing_same_index_is_idempotent_and_new_versions_do_not_replace(self):
        _,grant,catalog,result=index_inputs()
        with tempfile.TemporaryDirectory() as directory:
            first,digest=publish_semantic_index.install(result,grant,catalog,directory)
            first_bytes=first.read_bytes()
            same,same_digest=publish_semantic_index.install(result,grant,catalog,directory)
            self.assertEqual((first,digest),(same,same_digest))
            result["imageEmbeddings"]=[[0.0,1.0]]
            second,second_digest=publish_semantic_index.install(result,grant,catalog,directory)
            self.assertNotEqual(first,second)
            self.assertNotEqual(digest,second_digest)
            self.assertEqual(first_bytes,first.read_bytes())
            self.assertEqual(2,len(list(Path(directory).glob("*.json"))))

    def test_previously_indexed_prompt_is_rejected_without_creating_query_work(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            tenant,project,text="tenant-1","project-1","old prompt"
            scope=hashlib.sha256((tenant+"\n"+project).encode()).hexdigest()
            payload=b"{}"
            digest=hashlib.sha256(payload).hexdigest()
            index=root/f"{scope}.{digest}.json"
            index.write_bytes(payload)
            index.chmod(0o600)
            grant={"enabled":True,"tenant":tenant,"project":project,"expiresAt":"2099-01-01T00:00:00Z","queries":[text],
                   "previousQueries":[text],"models":{"text":{"revision":"text-r1","weights":{},"directory":"/unused"}},
                   "indexFile":str(index),"queryCacheFile":str(root/"query-cache.json"),"maxFrames":24}
            grant_file=root/"grant.json"
            grant_file.write_text(json.dumps(grant))
            grant_file.chmod(0o600)
            answer=query_semantic_index.query(grant_file,{"tenant":tenant,"project":project,"query":text})
            self.assertEqual("UNAUTHORIZED_QUERY",answer["availability"])
            self.assertFalse(Path(grant["queryCacheFile"]).exists())

    def test_cached_only_verification_never_starts_model_work(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            tenant,project,text="tenant-1","project-1","authorized prompt"
            scope=hashlib.sha256((tenant+"\n"+project).encode()).hexdigest()
            payload=b"{}"
            index_digest=hashlib.sha256(payload).hexdigest()
            index=root/f"{scope}.{index_digest}.json"
            index.write_bytes(payload)
            index.chmod(0o600)
            cache=root/"query-cache.json"
            grant={"enabled":True,"tenant":tenant,"project":project,"expiresAt":"2099-01-01T00:00:00Z","queries":[text],"previousQueries":[],
                   "models":{"text":{"revision":"text-r1","weights":{},"directory":"/unused"}},
                   "indexFile":str(index),"queryCacheFile":str(cache),"maxFrames":24}
            grant_file=root/"grant.json"
            grant_file.write_text(json.dumps(grant))
            grant_file.chmod(0o600)
            unknown=query_semantic_index.query(grant_file,{"tenant":tenant,"project":project,
                                                           "query":text,"cachedOnly":True})
            self.assertEqual("ANALYSIS_UNCERTAIN",unknown["availability"])
            self.assertFalse(cache.exists(), "A read must not create a cache file")
            expected={"availability":"MATCHES","method":"multilingual-clip-cosine.v1",
                      "indexVersion":"multilingual-clip.frames.v2","decisionPolicy":"robust-z.v1",
                      "queryDigest":hashlib.sha256(text.encode()).hexdigest(),"indexDigest":index_digest,
                      "textModelRevision":"text-r1","matches":[],"cached":False}
            query_semantic_index._cache_entry(cache,expected["queryDigest"],{"state":"COMPLETE",
                "indexDigest":index_digest,"modelRevision":"text-r1","result":expected})
            recovered=query_semantic_index.query(grant_file,{"tenant":tenant,"project":project,
                                                             "query":text,"cachedOnly":True})
            live=query_semantic_index.query(grant_file,{"tenant":tenant,"project":project,"query":text})
            self.assertEqual("ANALYSIS_UNCERTAIN", live["availability"])
            self.assertEqual([], live["matches"])
            self.assertTrue(recovered["cached"])
            self.assertEqual(index_digest,recovered["indexDigest"])
            self.assertEqual(expected["queryDigest"],recovered["queryDigest"])

    def test_only_one_worker_claims_a_prompt_for_model_inference(self):
        with tempfile.TemporaryDirectory() as directory:
            cache=Path(directory)/"query-cache.json"
            digest="a"*64
            claim={"state":"RUNNING","indexDigest":"b"*64,"modelRevision":"text-r1"}
            self.assertIsNone(query_semantic_index._cache_entry(cache,digest,claim,only_if_absent=True))
            second=query_semantic_index._cache_entry(cache,digest,claim,only_if_absent=True)
            self.assertEqual("RUNNING",second["state"])
            self.assertEqual(claim,query_semantic_index._cache_entry(cache,digest))

    def test_failed_prompt_claim_is_not_automatically_retried(self):
        with tempfile.TemporaryDirectory() as directory:
            cache=Path(directory)/"query-cache.json"
            digest="c"*64
            failed={"state":"FAILED","indexDigest":"d"*64,"modelRevision":"text-r1"}
            query_semantic_index._cache_entry(cache,digest,failed)
            claim=query_semantic_index._cache_entry(cache,digest,{"state":"RUNNING"},only_if_absent=True)
            self.assertEqual("FAILED",claim["state"])

    def test_revoked_live_grant_suppresses_a_cached_or_pending_query(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            tenant,project,text="tenant-1","project-1","authorized prompt"
            scope=hashlib.sha256((tenant+"\n"+project).encode()).hexdigest()
            payload=b"{}"
            index_digest=hashlib.sha256(payload).hexdigest()
            index=root/f"{scope}.{index_digest}.json"
            index.write_bytes(payload);index.chmod(0o600)
            grant={"enabled":True,"tenant":tenant,"project":project,"expiresAt":"2099-01-01T00:00:00Z","queries":[text],"previousQueries":[],
                   "models":{"text":{"revision":"text-r1","weights":{},"directory":"/unused"}},
                   "indexFile":str(index),"queryCacheFile":str(root/"cache.json"),"maxFrames":24}
            live=root/"live-grant.json"
            live.write_text(json.dumps(grant));live.chmod(0o600)
            grant_file=root/"worker-grant.json"
            grant_file.write_text(json.dumps(grant));grant_file.chmod(0o600)
            authorized_hash=hashlib.sha256(live.read_bytes()).hexdigest()
            revoked={**grant,"queries":["replacement prompt"]}
            live.write_text(json.dumps(revoked))
            answer=query_semantic_index.query(grant_file,{"tenant":tenant,"project":project,"query":text},
                live,authorized_hash)
            self.assertEqual("UNAUTHORIZED_QUERY",answer["availability"])
            self.assertFalse(Path(grant["queryCacheFile"]).exists())

    def test_no_match_suppresses_ranked_frames_and_confidence_is_bounded(self):
        availability,z_scores,order,scores=query_semantic_index.confidence_policy([0.25]*24)
        self.assertEqual("NO_MATCH",availability)
        self.assertEqual(0,len(order))
        self.assertTrue((z_scores<=8.0).all())
        availability,z_scores,order,scores=query_semantic_index.confidence_policy([0.1]*12+[0.11]*6+[0.115]*6)
        self.assertEqual("LOW_CONFIDENCE",availability)
        self.assertEqual(10,len(order))
        self.assertTrue((scores>=-1.0).all() and (scores<=1.0).all())
        self.assertTrue((z_scores>=-8.0).all() and (z_scores<=8.0).all())

    def test_numerical_noise_and_degenerate_scale_do_not_imply_event_presence(self):
        for scores in ([-.4]*23+[-.3999999], [.75]*24, [.2]*23+[.200001]):
            state, z, order, _ = query_semantic_index.confidence_policy(scores)
            self.assertEqual("NO_MATCH", state)
            self.assertFalse(z.any())
            self.assertEqual(0, len(order))
        state, z, order, _ = query_semantic_index.confidence_policy([0]*23+[1])
        self.assertEqual("LOW_CONFIDENCE", state)
        self.assertFalse(z.any())
        self.assertEqual(23, order[0])

    def test_repeated_frames_do_not_vote_twice_or_hide_diverse_evidence(self):
        import numpy as np
        frames = [{"rgbSha256":v} for v in ("a","a","b","c")]
        vectors = np.array([[1.,0.],[1.,0.],[.99,.14],[0.,1.]])
        _, candidates = query_semantic_index.ranked_evidence(frames, vectors, [.7,.7,.69,.6])
        self.assertEqual(["a","c","b"], [f["rgbSha256"] for f in candidates])
        _, unique = query_semantic_index.ranked_evidence(frames[1:], vectors[1:], [.7,.69,.6])
        self.assertEqual(unique, candidates)

    def test_policy_identity_is_distinct_without_consuming_another_attempt(self):
        key = query_semantic_index.decision_key
        current = key("prompt", "index", "revision", query_semantic_index.DECISION_POLICY)
        self.assertNotEqual(current, key("prompt", "index", "revision", "robust-z.v1"))
        self.assertNotEqual(current, key("prompt", "other", "revision", query_semantic_index.DECISION_POLICY))

    def test_expired_query_grant_is_rejected_before_creating_cache_work(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            tenant,project,text="tenant-1","project-1","authorized prompt"
            grant={"enabled":True,"tenant":tenant,"project":project,"expiresAt":"2000-01-01T00:00:00Z",
                   "queries":[text],"previousQueries":[],"models":{"text":{"revision":"text-r1","weights":{},"directory":"/unused"}},
                   "indexFile":str(root/"missing-index"),"queryCacheFile":str(root/"query-cache.json"),"maxFrames":24}
            grant_file=root/"grant.json";grant_file.write_text(json.dumps(grant));grant_file.chmod(0o600)
            answer=query_semantic_index.query(grant_file,{"tenant":tenant,"project":project,"query":text})
            self.assertEqual("UNAUTHORIZED_QUERY",answer["availability"])
            self.assertFalse(Path(grant["queryCacheFile"]).exists())


if __name__=="__main__":
    unittest.main()
