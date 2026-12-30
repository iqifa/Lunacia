"""Offline release checks. Build only a disposable image file tree, with no Docker daemon or credentials."""
import ast, contextlib, io, json, os, shutil, subprocess, sys, tempfile, unittest
from pathlib import Path
from unittest.mock import patch
import init, server

HERE=Path(__file__).resolve().parent

class Distribution(unittest.TestCase):
    def test_docker_copy_includes_runtime_only(self):
        rules=(HERE/".dockerignore").read_text(encoding="utf8").splitlines()
        self.assertEqual(rules[0],"*")
        self.assertIn("!static/**",rules)
        included={s[1:] for s in rules if s.startswith("!")}
        recipe=(HERE/"Dockerfile").read_text(encoding="utf8").splitlines()
        copied={part for line in recipe if line.startswith("COPY ") for part in line.split()[1:-1]}
        self.assertFalse(copied-included, "Docker context excludes a required file")
        self.assertEqual(included-copied,{"static/**"})
        self.assertFalse({"data/","private.json",".env"}&included)
        with tempfile.TemporaryDirectory() as folder:
            for path in copied:
                if path=="static/": shutil.copytree(HERE/path,Path(folder)/path)
                else: shutil.copyfile(HERE/path,Path(folder)/path)
            self.assertTrue((Path(folder)/"static"/"index.html").is_file())
            for path in Path(folder).glob("*.py"):
                for node in ast.walk(ast.parse(path.read_text(encoding="utf8"))):
                    modules=([x.name for x in node.names] if isinstance(node,ast.Import)
                             else [node.module] if isinstance(node,ast.ImportFrom) else [])
                    for name in modules:
                        filename=name.split(".")[0]+".py"
                        if (HERE/filename).is_file(): self.assertIn(filename,copied)
            check=subprocess.run([sys.executable,"-B","-c",
                "from pathlib import Path; import server; "
                "assert Path(server.__file__).samefile(Path.cwd()/'server.py'), 'wrong server module'; "
                "assert not server.Gateway({}).av_ready, 'unexpected AV configuration'; "
                "assert callable(server.application), 'missing WSGI entry point'"],
                cwd=folder,timeout=15,capture_output=True)
            self.assertEqual(check.returncode,0,check.stderr.decode("utf8","replace"))

    def test_optional_av_config_keeps_original_auth_and_key(self):
        with tempfile.TemporaryDirectory() as folder,patch.dict(os.environ,{"QINGYAN_DIR":folder}):
            path=Path(folder)/"private.json"
            baseline=dict(DATA_KEY="fixture_data",DEVICE_TOKEN="fixture_device",ADMIN_TOKEN="fixture_admin",
                          MODEL_ID="fixture_chat",MODEL_KEY="fixture_chat_key")
            path.write_text(json.dumps(baseline),encoding="utf8")
            def run(*items):
                log=io.StringIO()
                with patch.object(sys,"argv",["init.py","--configure-av"]),patch("builtins.input",side_effect=items),\
                        patch.object(init,"prompt_key",return_value="fixture_audio_key"),contextlib.redirect_stdout(log):
                    init.run()
                self.assertNotIn("fixture_audio_key",log.getvalue())
                cfg=json.loads(path.read_text(encoding="utf8"))
                for k,v in baseline.items(): self.assertEqual(cfg[k],v)
                return server.Gateway(cfg)
            self.assertTrue(run("gemini-offline","0.1").av_ready)
            self.assertTrue(run("").av_ready)
            self.assertFalse(run("off").av_ready)
            with self.assertRaises(SystemExit): run("../not-a-model")

if __name__=="__main__": unittest.main()
