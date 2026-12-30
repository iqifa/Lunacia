"""Offline regression tests. No model files, packages or network required."""
import io
import os
import threading
import unittest
from contextlib import redirect_stderr, redirect_stdout
from unittest.mock import patch

import semantic


def memory(key, text, cues=()):
    return dict(id=key, text=text, category="user", cues=cues)


class LocalTests(unittest.TestCase):
    def setUp(self):
        env = patch.dict(os.environ, LUNACIA_EMBED_MODEL="", LUNACIA_EMBED_TOKENIZER="",
                         LUNACIA_EMBED_POOLING="mean")
        env.start()
        self.addCleanup(env.stop)
        semantic.clear_cache()
        self.addCleanup(semantic.clear_cache)

    def test_related_unrelated_and_synonyms(self):
        for query, yes, no in (
            ("今天终于找到鼓手了", "一直想组一支乐队", "准备学小提琴"),
            ("刚刚发出简历", "在考虑换工作", "这周上班太忙"),
            ("昨晚又睡不着", "最近经常失眠", "周末一起露营"),
            ("想要一台望远镜", "经常去山上观星", "想拍照记录生活"),
            ("跑步很累", "他想挑战马拉松", "喜欢篮球"),
            ("晚上再烤一炉面包", "在学烘焙", "晚饭喝茶"),
            ("航班取消了", "正在计划一次旅行", "打算考驾照"),
            ("我又牙疼了", "打算周二去看牙医", "前天头痛"),
            ("I adopted a kitten.", "特别喜欢小猫", "他常常遛狗"),
            ("想学摄影", "I bought a CAMERA!", "想学素描"),
            ("debugging all night", "喜欢写代码", "想配新电脑"),
            ("明天要面试", "Seeking a job", "明天是周一"),
        ):
            with self.subTest(query=query):
                hits = semantic.scores(query, [memory("yes", yes), memory("no", no)])
                self.assertGreaterEqual(hits["yes"], .4)
                self.assertLess(hits["no"], .4)

    def test_no_literal_or_substring_boost(self):
        for query, text in (("我是一只小猫", "我是一只小猫"), ("蓝色石子", "蓝色石子"),
                            ("bandage", "鼓手"), ("education", "小猫"),
                            ("好好过生活", "生日"), ("画画", "画画是他的爱好")):
            self.assertEqual(semantic.scores(query, [memory(1, text)]), {1: 0.})

    def test_generated_cues(self):
        rows = [memory("name", "帮朋友布展", ["云栖计划"]),
                memory("alias", "经常去那里散心", ["拍照"]),
                memory("edge", "入门的第一个爱好", ["相机"]),
                memory("noise", "随口说的", ["朋友", "生活", "今天", "计划"]),
                memory("junk", "无效", ["x", "a"*19, "foo@bar", "id12345", 5, "云栖计划"]),
                memory("boundary", "约定的昵称", ["nick"])]
        scores = semantic.scores("今天要和朋友聊云栖计划、摄影，nickname 是什么", rows)
        for key in ("name", "alias", "edge"):
            self.assertGreaterEqual(scores[key], .4)
        for key in ("noise", "junk", "boundary"):
            self.assertEqual(scores[key], 0.)
        self.assertGreater(semantic.scores("nickname: Nick", rows)["boundary"], .4)

    def test_learned_links_require_independent_evidence_and_expire(self):
        link = ["云栖计划", "白鸽工坊"]
        first, second = memory(1, "筹备展览", link), memory(2, "整理邀请函", link)
        target = memory(3, "白鸽工坊准备开张了")
        query = "云栖计划进度怎么样了"
        self.assertGreaterEqual(semantic.scores(query, [first, second, target])[3], .4)
        for rows in ([target], [second, target], [first, dict(first, id=4), target]):
            self.assertEqual(semantic.scores(query, rows)[3], 0.)
        batch = [dict(first, source=["turn1"]), dict(second, source=["turn1"]), target]
        self.assertEqual(semantic.scores(query, batch)[3], 0.)
        batch[1]["source"] = ["turn2"]
        self.assertGreaterEqual(semantic.scores(query, batch)[3], .4)
        more = [memory(5, "合影", ["白鸽工坊", "黑砂滩"]),
                memory(6, "聚会", ["白鸽工坊", "黑砂滩"]), memory(7, "要去黑砂滩")]
        self.assertEqual(semantic.scores(query, [first, second, target, *more])[7], 0.)

    def test_implicit_concepts_and_common_background(self):
        rows = [memory(1, "喜欢边读书边喝咖啡"), memory(2, "一边阅读一边喝拿铁"),
                memory(3, "今天去了书店")]
        self.assertGreaterEqual(semantic.scores("咖啡", rows)[3], .4)
        extra = [memory(4+i, f"今天读书第{i}次") for i in range(12)]
        self.assertEqual(semantic.scores("咖啡", rows+extra)[3], 0.)

    def test_bad_rows_and_empty_input(self):
        rows = [memory("none", None), memory("bad", {}, 1), memory("ok", "鼓手", "乐队"),
                {}, None]
        self.assertEqual(semantic.scores("", rows), {"none": 0., "bad": 0., "ok": 0.})
        self.assertGreater(semantic.scores("乐队", rows)["ok"], .4)
        self.assertEqual(semantic.scores("anything", []), {})

    def test_bounded_and_clearable(self):
        rows = [memory(str(i), f"第{i}条，主题是吉他", ["排练", "独奏", "演艺", "曲目", "旋律"])
                for i in range(800)]
        for offset in ("旧", "新"):
            result = semantic.scores("乐队", [dict(r, text=offset+r["text"]) for r in rows])
            self.assertEqual(len(result), 800)
            self.assertTrue(all(.4 <= value <= 1. for value in result.values()))
        self.assertLessEqual(semantic._features.cache_info().currsize, 1024)
        semantic.clear_cache()
        self.assertEqual(semantic._features.cache_info().currsize, 0)


class _Vector(tuple):
    def dot(self, other):
        return sum(a*b for a, b in zip(self, other))


class _FakeEncoder:
    def __init__(self, *config):
        self.calls = []

    def encode(self, texts):
        self.calls.append(texts)
        return [_Vector((1., 0.) if t in ("方向", "指北针") else (0., 1.)) for t in texts]


class EncoderTests(unittest.TestCase):
    def setUp(self):
        env = patch.dict(os.environ, LUNACIA_EMBED_MODEL="local-mock",
                         LUNACIA_EMBED_TOKENIZER="", LUNACIA_EMBED_POOLING="mean")
        env.start()
        self.addCleanup(env.stop)
        semantic.clear_cache()
        self.addCleanup(semantic.clear_cache)
        self.rows = [memory("north", "指北针"), memory("other", "菜单")]

    @patch.object(semantic, "_Encoder", _FakeEncoder)
    def test_lazy_model_cache_and_clear(self):
        self.assertEqual(semantic.mode(), "local")
        self.assertEqual(semantic.scores("方向", self.rows), {"north": 1., "other": 0.})
        self.assertEqual(semantic.mode(), "onnx")
        engine = semantic._engine
        semantic.scores("方向", self.rows)
        self.assertEqual(engine.encoder.calls[-1], ["方向"])
        semantic.clear_cache()
        self.assertFalse(engine.cache)
        self.assertEqual(semantic.mode(), "local")

    @patch.object(semantic, "_Encoder", _FakeEncoder)
    def test_suppress_uniform_cosine_background(self):
        rows = [memory(i, f"物件{i}") for i in range(7)]
        self.assertEqual(semantic.scores("无关内容", rows), {i: 0. for i in range(7)})
        self.assertEqual(semantic.mode(), "onnx")

    def test_load_failure_retries_only_after_reset(self):
        out = io.StringIO()
        with patch.object(semantic, "_Encoder", side_effect=ValueError("private model path")) as fake:
            with redirect_stderr(out), redirect_stdout(out):
                for _ in range(2):
                    semantic.scores("方向", self.rows)
                    self.assertEqual(semantic.mode(), "local")
                fake.assert_called_once()
                semantic.clear_cache()
                semantic.scores("方向", self.rows)
                self.assertEqual(fake.call_count, 2)
        self.assertEqual(out.getvalue(), "")

    def test_invalid_paths_fail_before_filesystem_or_network(self):
        with patch("socket.socket") as network, patch.object(semantic.Path, "is_file") as exists:
            for invalid in ("https://invalid/model.onnx", "//host/share", r"\\host\share",
                            "remote-model-id"):
                os.environ["LUNACIA_EMBED_MODEL"] = invalid
                self.assertGreater(semantic.scores("鼓手", [memory("a", "乐队")])["a"], .4)
                self.assertEqual(semantic.mode(), "local")
            network.assert_not_called()
            exists.assert_not_called()

    def test_inference_failure_is_quiet_and_sticky(self):
        out = io.StringIO()
        with patch.object(semantic, "_Encoder") as fake, redirect_stderr(out), redirect_stdout(out):
            fake.return_value.encode.side_effect = ValueError("private input")
            rows = [memory(1, "想组乐队")]
            for _ in range(2):
                self.assertGreater(semantic.scores("鼓手", rows)[1], .4)
                self.assertEqual(semantic.mode(), "local")
            fake.assert_called_once()
        self.assertEqual(out.getvalue(), "")

    def test_clear_during_load_never_publishes_retired_model(self):
        started, release = threading.Event(), threading.Event()

        def load(*args):
            started.set()
            release.wait(4)
            return _FakeEncoder()

        with patch.object(semantic, "_Encoder", load):
            thread = threading.Thread(target=semantic.scores, args=("方向", self.rows))
            thread.start()
            try:
                self.assertTrue(started.wait(2))
                self.assertEqual(semantic.mode(), "local")
                semantic.clear_cache()
                self.assertTrue(thread.is_alive())
            finally:
                release.set()
                thread.join(2)
            self.assertFalse(thread.is_alive())
            self.assertEqual(semantic.mode(), "local")

    def test_clear_during_warmup_drops_queued_work(self):
        started, release = threading.Event(), threading.Event()
        workers = []

        class SlowEncoder(_FakeEncoder):
            def encode(self, texts):
                if texts[0] != "方向":
                    workers.append(threading.current_thread())
                    started.set()
                    release.wait(4)
                return super().encode(texts)

        with patch.object(semantic, "_Encoder", SlowEncoder):
            rows = self.rows + [memory(str(i), f"第{i}条") for i in range(798)]
            result = semantic.scores("方向", rows)
            engine = semantic._engine
            try:
                self.assertEqual(result["north"], 1.)
                self.assertTrue(started.wait(2))
                self.assertTrue(engine.queue)
                self.assertLessEqual(len(engine.encoder.calls[0]), 8)
                semantic.clear_cache()
            finally:
                release.set()
                for thread in workers:
                    thread.join(2)
            self.assertFalse(engine.queue)
            self.assertFalse(engine.cache)
            self.assertEqual(semantic.mode(), "local")


if __name__ == "__main__":
    unittest.main()
