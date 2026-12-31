"""Offline semantic evidence, independent of lexical similarity, age and importance.

The default backend recognizes a small bilingual vocabulary plus concepts named
in the caller's cues. Only the records *in this call* can establish associations.
To enable a trusted, already installed BERT encoder set LUNACIA_EMBED_MODEL to
an absolute .onnx path, optionally LUNACIA_EMBED_TOKENIZER (tokenizer.json
alongside the model by default) and LUNACIA_EMBED_POOLING (mean or cls).
No model hub, HTTP, disk cache or retrieval service is used.
"""
import math
import os
import re
import threading
import time
import unicodedata
from collections import Counter, OrderedDict
from functools import lru_cache
from pathlib import Path


# The first word identifies a meaning. Separate rows are related only by
# explicit edges below, never by transitive closure across an entire domain.
_CONCEPTS = """
band 乐队 樂隊 乐团 樂團 乐手 组团演出 bands
drums 打鼓 鼓手 架子鼓 爵士鼓 鼓棒 鼓点 drum drummer drummers drumkit
bass 贝斯 貝斯 贝司 低音吉他 bassist bassists
guitar 吉他 吉它 吉他手 电吉他 木吉他 guitarist guitars
vocals 主唱 歌手 唱歌 声乐 人声 singer vocalist singing
rehearsal 合奏 合练 排练 排练室 练团 rehearsals rehearse
concert 演唱会 音乐会 音乐节 巡演 演出 livehouse concerts gig
rock 摇滚 搖滾 朋克 punk
piano 钢琴 鋼琴 琴键 钢琴曲 pianist
violin 小提琴 提琴 violinist
composition 编曲 作曲 写歌 谱曲 composing songwriting
music 音乐 音樂 听歌 歌曲 歌单 乐曲 乐器 乐理 melody playlist musician
recording 录音 混音 录音棚 音轨 音频 mixing
camera 相机 相機 单反 微单 胶片机 cameras
photo 摄影 拍照 拍片 拍照片 拍摄 照相 照片 photography photos photograph photographer
lens 镜头 镜頭 光圈 焦距 快门 长焦 lenses aperture
drawing 绘画 画画 插画 素描 速写 水彩 画笔 美术 画师 painting sketch illustration
movie 电影 影片 影戏 看电影 观影 movies film films cinema
director 导演 分镜 剧本 screenplay
books 读书 看书 阅读 书籍 图书 书单 书店 书架 reading book bookstore
novel 小说 小說 故事书 长篇小说 小说家 fiction novels
writing 写作 写文 写书 码字 稿子 作者 writer manuscript
poetry 诗歌 写诗 诗词 诗人 古诗 poem poems poet
game 游戏 打游戏 电子游戏 打机 玩游戏 games gaming
console 游戏机 主机游戏 掌机 任天堂 nintendo playstation xbox
chess 国际象棋 象棋 棋局 下棋 棋手 checkmate
cat 猫咪 小猫 养猫 猫猫 猫主子 喵星人 猫粮 猫砂 橘猫 奶猫 cats kitten kittens feline
dog 狗狗 小狗 养狗 汪星人 遛狗 狗粮 柴犬 金毛 dogs puppy puppies canine
pets 宠物 毛孩子 铲屎官 宠物医院 兽医 pet vet veterinarian
plants 绿植 植物 盆栽 养花 园艺 花园 浇水 gardening garden plant
cooking 做饭 做菜 下厨 烹饪 厨艺 炒菜 菜谱 食谱 厨房 cook chef recipe recipes
baking 烘焙 烤箱 烤面包 揉面 发酵 烘培 bakery bake
bread 面包 吐司 欧包 法棍 sourdough
dessert 甜点 甜品 蛋糕 曲奇 饼干 desserts cake cookies
coffee 咖啡 拿铁 美式咖啡 浓缩咖啡 手冲 咖啡豆 latte espresso cafe
tea 茶叶 喝茶 泡茶 乌龙茶 绿茶 红茶 普洱 奶茶 抹茶 matcha
vegetarian 素食 吃素 素餐 全素 vegan
sleep 睡眠 睡觉 休息不好 睡得 入睡 睡前 早睡 睡意 sleeping bedtime
insomnia 失眠 睡不着 睡不著 难入睡 难以入睡 辗转反侧 夜不能寐 入睡困难 睡不好 sleepless
tired 疲惫 疲劳 好累 太累 困倦 很困 精疲力尽 exhausted fatigue sleepy
stress 压力 焦虑 紧张 负担大 心烦 担心 忐忑 anxiety anxious nervous stressed
sad 难过 伤心 沮丧 低落 不开心 郁闷 失落 sadness unhappy upset
joy 开心 高兴 快乐 喜悦 愉快 幸福 happy happiness joyful
fitness 健身 锻炼 体能 运动健身 健身房 增肌 力量训练 gym workout exercise
running 跑步 慢跑 晨跑 夜跑 长跑 跑鞋 跑团 配速 jogging runner
marathon 马拉松 半马 全马 半程马拉松 marathons
cycling 骑车 骑行 自行车 单车 bike bicycle cyclist
swimming 游泳 泳池 自由泳 蛙泳 swim swimmer
climbing 攀岩 登山 爬山 登顶 爬山顶 mountaineering
hiking 徒步 远足 走山 登山杖 徒步旅行 hike trekking
camping 露营 帐篷 野营 营地 camp tent
football 足球 踢球 足球队 世界杯 soccer
basketball 篮球 打篮球 运球 投篮 nba
badminton 羽毛球 羽球
travel 旅行 旅游 旅途 出游 出国游 游玩 度假 行程 旅程 trip vacation tourism travelling traveling
flight 飞机 航班 机票 机场 登机 起飞 航空 flights airplane airport airline
passport 护照 签证 出入境 visa
hotel 酒店 民宿 旅馆 住宿 订房 hotels hostel
train 火车 高铁 动车 铁路 火车票 railway
car 汽车 轿车 开车 买车 驾车 新车 自驾 cars driving automobile
drivingtest 驾照 驾校 驾考 学车 科目二 科目三
moving 搬家 乔迁 搬迁 搬走 新家 relocation movinghouse
rent 租房 房租 租金 房东 租约 合租 rental landlord tenant
house 住房 房子 买房 公寓 新房 房产 apartment housing
decor 装修 家装 家具 室内设计 furniture renovation
job 求职 找工作 找份工作 应聘 跳槽 招聘 换工作 找个工作 就职 职位 就业 jobsearch jobs hiring career
resume 简历 投简历 投递简历 简歷 résumé cv
interview 面试 面試 初面 二面 终面 面试官 interviews interviewer
offer 录用 拿到offer 入职 收到offer 聘用 聘书
resign 辞职 离职 裸辞 辞工 辞掉工作 resignation
overtime 加班 熬夜赶工 通宵工作
workplace 职场 上班 公司 同事 办公室 老板 colleague office coworkers
exam 考试 备考 复习 应试 考场 考试成绩 考证 分数 exams testprep
university 大学 高校 本科 大学生 大学校园 college campus
graduate 研究生 考研 读研 读博 硕士 博士 复试 phd postgraduate
thesis 论文 毕设 答辩 毕业设计 毕业论文 dissertation
english 英语 英文 外语 口语 雅思 托福 背单词 ielts toefl
coding 编程 写代码 程序员 程序设计 软件开发 代码 coding programming programmer coder
python 蟒蛇语言 python3
javascript 前端 typescript js
debug 调试 报错 修复错误 程序故障 排查错误 bug debugging
software 软件 应用程序 app 应用开发 softwaredev
robot 机器人 机械臂 机器狗 robotics robots
ai 人工智能 机器学习 深度学习 大模型 神经网络 语言模型 llm
computer 电脑 计算机 笔记本电脑 台式机 笔电 laptop pc
hardware 显卡 主板 处理器 内存条 装机 gpu cpu
phone 手机 智能手机 手機 smartphone iphone
astronomy 天文 观星 星空 星星 繁星 星座 银河 天体 stargazing stars
telescope 望远镜 天文望远镜 telescopes
planet 行星 星球 太阳系 土星 木星 火星 金星 planets mars jupiter
space 太空 宇宙 航天 飞船 卫星 火箭 cosmos universe
weather 天气 气象 天气预报 气温 预报 forecast
rain 下雨 暴雨 雨天 阴雨 降雨 雨伞 雨衣 rainy raining umbrella
wedding 结婚 婚礼 婚纱 婚宴 订婚 求婚 婚姻 marriage married engagement
birthday 生日 庆生 生辰 birthdays
gift 礼物 礼品 送礼 送什么 gifts presents
medical 看病 就诊 挂号 看医生 医院 大夫 门诊 复诊 doctor hospital clinic
dentist 牙医 补牙 牙疼 牙痛 拔牙 看牙 洗牙 dental toothache
headache 头疼 头痛 偏头痛 migraine
money 省钱 存钱 攒钱 储蓄 理财 savings saving
budget 预算 开销 支出 记账 花费 expenses budgeting
"""
_RELATED = """
band drums bass guitar vocals rehearsal concert rock
music band vocals guitar piano violin composition recording concert
rehearsal drums bass guitar vocals
composition recording vocals piano
photo lens camera
camera lens
movie director
books novel poetry
writing novel poetry
game console
pets cat dog
baking cooking bread dessert
sleep insomnia tired
fitness running cycling swimming
running marathon
hiking climbing camping
travel flight passport hotel train
flight passport
car drivingtest
moving house rent decor
house rent decor
job resume interview offer resign
interview resume offer
workplace overtime resign
exam graduate english
university graduate thesis
graduate thesis
coding python javascript debug software
computer hardware
astronomy telescope planet space
space planet
weather rain
wedding gift
birthday gift
medical dentist
money budget
"""
_WORDS = {}
for _line in _CONCEPTS.strip().splitlines():
    _group, *_aliases = _line.split()
    for _alias in (_group, *_aliases):
        _WORDS[_alias] = _group
_EDGES = {key: set() for key in _WORDS.values()}
for _line in _RELATED.strip().splitlines():
    _group, *_neighbors = _line.split()
    for _other in _neighbors:
        _EDGES[_group].add(_other)
        _EDGES[_other].add(_group)

_HAN = re.compile(r"[\u3400-\u9fff]")
_LATIN = re.compile(r"[a-zÀ-ÿ][a-z0-9À-ÿ]*")
_CHINESE = re.compile("|".join(sorted(
    (w for w in _WORDS if _HAN.search(w)), key=len, reverse=True)))
_QUOTED = re.compile(r"[《「“]([^》」”\n]{2,18})[》」”]")
_GENERIC = frozenset("""
今天 昨天 明天 最近 一直 以后 周末 上次 之前 已经 终于 现在 时候 日常 生活
朋友 我们 自己 个人 用户 聊天 对话 喜欢 讨厌 兴趣 爱好 偏好 计划 话题 活动
开心 分享 事情 问题 目标 想要 需要 工作 娱乐 经历 记忆 学习 其他 相关 共同
the and this that with today tomorrow yesterday like love about want going for from
""".split())
_LIMIT = 1024  # database holds at most 800 memories


def _normalize(text, size):
    if not isinstance(text, str):
        return ""
    return " ".join(unicodedata.normalize("NFKC", text[:size]).casefold().split())[:size]


def _cues(record):
    values = record.get("cues")
    if not isinstance(values, (tuple, list)):
        return ()
    out = []
    for value in values[:5]:
        if not isinstance(value, str) or not 2 <= len(value) <= 18:
            continue
        word = _normalize(value, 18)
        if (len(word) >= 2 and word not in _GENERIC and
                (_HAN.search(word) or _LATIN.search(word)) and
                not re.search(r"[@/:=]|\d{4}", word)):
            out.append(word)
    return tuple(dict.fromkeys(out))


def _concepts(text):
    # Remember which surface form supplied each concept. Identical literal
    # matches belong to the lexical scorer, not to the synonym score.
    found = {}
    for token in _CHINESE.findall(text) + _LATIN.findall(text):
        if token in _WORDS:
            found.setdefault(_WORDS[token], token)
    return found


def _mentioned(term, text):
    # Don't put private terms into Python's process-wide regex cache.
    start = text.find(term)
    while start >= 0:
        end = start + len(term)
        if _HAN.search(term) or (
                (not start or not (text[start-1].isascii() and text[start-1].isalnum())) and
                (end == len(text) or not (text[end].isascii() and text[end].isalnum()))):
            return True
        start = text.find(term, start + 1)
    return False


def _extract(text, cues):
    words = _concepts(text)
    labels = {}
    for cue in cues:
        labels.update(_concepts(cue))
    # Proper names and model-generated labels can link subjects outside the
    # dictionary. Prefixing keeps them distinct from concept identifiers.
    extras = {":" + term for term in (*cues, *_QUOTED.findall(text))
              if term not in _WORDS and term not in _GENERIC}
    return words, labels, frozenset(words.keys() | labels.keys() | extras)


def _associations(features, query_keys, origins):
    """One hop only. Learn associations from distinct, focused memories.

    Recompute on each call so a deletion or change to the eligible set takes
    effect immediately. Never retain a global graph learned from private data.
    """
    support, frequency, seen = Counter(), Counter(), set()
    evidence = {}
    for key, text, _, (_, _, tags) in features:
        if text in seen or len(tags) > 8:
            continue
        seen.add(text)
        # One chat batch can produce several summaries. Count a given pair
        # only once per source, and never form a pair across two summaries.
        subjects, pairs = evidence.setdefault(origins.get(key, key), (set(), set()))
        subjects.update(tags)
        pairs.update((seed, target) for seed in tags & query_keys for target in tags - query_keys)
    for subjects, pairs in evidence.values():
        frequency.update(subjects)
        support.update(pairs)
    related = {}
    for (seed, target), count in support.items():
        if count < 2 or (len(evidence) >= 10 and frequency[target] > .45 * len(evidence)):
            continue
        confidence = count / math.sqrt(frequency[target] * frequency[seed])
        if confidence >= .5:
            related[target] = max(related.get(target, 0), .34 + .2 * confidence)
    return dict(sorted(related.items(), key=lambda kv: (-kv[1], kv[0]))[:6])


def _local(query, rows, origins, extract):
    features = [(key, text, cues, extract(text, cues)) for key, text, cues in rows]
    q = _concepts(query)
    direct_cues = {cue for _, _, cues in rows for cue in cues if _mentioned(cue, query)}
    seeds = set(q) | {":" + x for x in direct_cues}
    # A quoted name in two records can be recognized without quotes in chat.
    names = {tag for _, _, _, (_, _, tags) in features for tag in tags if tag.startswith(":")}
    seeds.update(tag for tag in names if _mentioned(tag[1:], query))
    neighbors = {name for key in q for name in _EDGES[key]} - q.keys()
    bridges = _associations(features, seeds, origins) if seeds else {}
    hits = {}
    for key, text, cues, (words, labels, tags) in features:
        value = 0.0
        if any(q[k] != words[k] for k in q.keys() & words.keys()):
            value = .84
        if any(c in direct_cues and not _mentioned(c, text) for c in cues):
            value = max(value, .78)
        if (q.keys() & labels.keys()) - words.keys():
            value = max(value, .72)
        if neighbors & words.keys():
            value = max(value, .62)
        if neighbors & labels.keys():
            value = max(value, .54)
        for link, weight in bridges.items():
            if link in tags or (link.startswith(":") and _mentioned(link[1:], text)):
                value = max(value, weight)
        hits[key] = value
    return hits


def _configuration():
    return (os.environ.get("LUNACIA_EMBED_MODEL", "").strip(),
            os.environ.get("LUNACIA_EMBED_TOKENIZER", "").strip(),
            os.environ.get("LUNACIA_EMBED_POOLING", "mean").strip().lower())


def _file(value):
    # Validate before any filesystem access. Never resolve a URL or UNC share.
    if (not value or "://" in value or value.startswith(("//", "\\"))
            or not Path(value).is_absolute() or not Path(value).is_file()):
        raise ValueError("Expected a local file")
    return value


class _Encoder:
    """CPU-only local BERT inference. No model IDs, downloads or custom ops."""
    def __init__(self, model, tokenizer, pooling):
        if pooling not in ("mean", "cls"):
            raise ValueError("Unsupported pooling")
        model = _file(model)
        tokenizer = _file(tokenizer or str(Path(model).with_name("tokenizer.json")))
        import numpy as np
        import onnxruntime as ort
        from tokenizers import Tokenizer
        self.np = np
        self.pooling = pooling
        options = ort.SessionOptions()
        options.intra_op_num_threads = 2
        options.inter_op_num_threads = 1
        options.log_severity_level = 4
        if hasattr(ort, "disable_telemetry_events"):
            ort.disable_telemetry_events()
        self.session = ort.InferenceSession(model, sess_options=options, providers=["CPUExecutionProvider"])
        inputs = {v.name: v for v in self.session.get_inputs()}
        if not {"input_ids", "attention_mask"} <= inputs.keys() <= {
                "input_ids", "attention_mask", "token_type_ids"}:
            raise ValueError("Unsupported inputs")
        types = {"tensor(int32)": np.int32, "tensor(int64)": np.int64}
        self.dtypes = {k: types[v.type] for k, v in inputs.items()}
        batch, length = inputs["input_ids"].shape
        self.batch = batch if isinstance(batch, int) else 8
        self.length = length if isinstance(length, int) else None
        if isinstance(batch, int) and batch != 1:
            raise ValueError("Only dynamic or single-item batches supported")
        if self.length is not None and not 8 <= self.length <= 512:
            raise ValueError("Unsupported token count")
        outputs = [v for v in self.session.get_outputs() if len(v.shape) == 3]
        if not outputs:
            raise ValueError("Missing token embeddings")
        self.output = next((v.name for v in outputs if v.name == "last_hidden_state"), outputs[0].name)
        self.tokenizer = Tokenizer.from_file(tokenizer)
        self.pad = self.tokenizer.token_to_id("[PAD]") or 0
        self.tokenizer.no_padding()
        self.tokenizer.enable_truncation(max_length=self.length or 192)
        self.lock = threading.Lock()

    def _batch(self, texts):
        np = self.np
        examples = [self.tokenizer.encode(text) for text in texts]
        width = self.length or max(len(e.ids) for e in examples)
        if not width or any(not e.ids for e in examples):
            raise ValueError("Empty embedding")
        shape = (len(texts), width)
        feed = {name: np.full(shape, self.pad if name == "input_ids" else 0, dtype=dtype)
                for name, dtype in self.dtypes.items()}
        for i, e in enumerate(examples):
            n = len(e.ids)
            feed["input_ids"][i, :n] = e.ids
            feed["attention_mask"][i, :n] = e.attention_mask
            if "token_type_ids" in feed:
                feed["token_type_ids"][i, :n] = e.type_ids
        vectors = self.session.run([self.output], feed)[0]
        if vectors.ndim != 3 or vectors.shape[:2] != shape or not 1 <= vectors.shape[2] <= 4096:
            raise ValueError("Unexpected model output")
        if self.pooling == "cls":
            pooled = vectors[:, 0, :].astype(np.float32)
        else:
            # The constant mean divisor cancels during L2 normalization.
            mask = feed["attention_mask"].astype(np.float32)
            pooled = np.einsum("bt,btd->bd", mask, vectors.astype(np.float32, copy=False))
        norm = np.linalg.norm(pooled, axis=1, keepdims=True)
        if not np.all(np.isfinite(norm)) or np.any(norm < 1e-8):
            raise ValueError("Invalid embedding")
        return list(pooled / norm)

    def encode(self, texts):
        output = []
        for i in range(0, len(texts), self.batch):
            with self.lock:
                output.extend(self._batch(texts[i:i+self.batch]))
        return output


_lock = threading.RLock()
_loading = threading.Lock()
_features = lru_cache(maxsize=_LIMIT)(_extract)
_config = None
_engine = None


class _Dense:
    """One bounded in-memory cache per model, with a single lazy warm-up worker."""
    def __init__(self, config):
        self.encoder = _Encoder(*config)
        self.cache = OrderedDict()
        self.queue = OrderedDict()
        self.active = set()
        self.warming = False

    def _insert(self, texts, vectors):
        for text, vector in zip(texts, vectors):
            self.active.discard(text)
            self.cache[text] = vector
            self.cache.move_to_end(text)
            self.queue.pop(text, None)
            if len(self.cache) > _LIMIT:
                self.cache.popitem(last=False)

    def _enqueue(self, texts):
        """Caller holds _lock. Return True only to the new worker's owner."""
        for text in texts:
            if text not in self.cache and text not in self.active:
                self.queue[text] = None
                if len(self.queue) > _LIMIT:
                    self.queue.popitem(last=False)
        if self.queue and not self.warming:
            self.warming = True
            return True
        return False

    def _warm(self):
        try:
            while True:
                with _lock:
                    if _engine is not self or not self.queue:
                        self.warming = False
                        return
                    texts = [self.queue.popitem(last=False)[0] for _ in range(min(8, len(self.queue)))]
                    self.active.update(texts)
                vectors = self.encoder.encode(texts)
                with _lock:
                    if _engine is self:
                        self._insert(texts, vectors)
                # Yield the model lock to a waiting foreground query between batches.
                time.sleep(.001)
        except Exception:
            _disable(self)

    def score(self, query, rows):
        texts = list(dict.fromkeys(text for _, text, _ in rows))
        with _lock:
            if _engine is not self:
                return {}
            missing = [text for text in texts if text not in self.cache and text not in self.active]
            # Claim new records once, ahead of the background worker. A foreground
            # request never races the worker to encode the same memory.
            first = missing[:7]
            for text in first:
                self.queue.pop(text, None)
            self.active.update(first)
            if not first and not any(text in self.cache for text in texts):
                return {}  # all candidates are warming, use immediate local evidence
        q, *vectors = self.encoder.encode([query, *first])
        with _lock:
            if _engine is not self:
                return {}
            self._insert(first, vectors)
            if self._enqueue(missing[7:]):
                threading.Thread(target=self._warm, name="semantic-warm", daemon=True).start()
            ready = [(key, self.cache[text]) for key, text, _ in rows if text in self.cache]
        values = {key: float(q.dot(vector)) for key, vector in ready}
        if not values or not all(math.isfinite(score) for score in values.values()):
            raise ValueError("Invalid scores")
        # A high common cosine background is normal for some Chinese encoders.
        # Suppress that background instead of deeming every memory relevant.
        ordered = sorted(values.values())
        baseline = max(.42, ordered[len(ordered)//2]) if len(ordered) >= 5 else .42
        # A modest similarity can still be useful when it is clearly isolated.
        isolated = len(ordered) >= 5 and ordered[-1] - ordered[-2] >= .065
        cutoff = baseline + (.085 if isolated else .1)
        return {key: min(1., (value-baseline)/max(.12, 1-baseline))
                for key, value in values.items() if value >= cutoff}


def _disable(engine):
    global _engine
    with _lock:
        engine.cache.clear()
        engine.queue.clear()
        engine.active.clear()
        if _engine is engine:
            _engine = None


def _backend(features):
    global _config, _engine
    config = _configuration()
    with _lock:
        if features is not _features:
            return None
        if config == _config:
            return _engine
        if _engine is not None:
            _disable(_engine)
        if not config[0]:
            _config = config
            return None
        if not _loading.acquire(blocking=False):
            return None
    try:
        # Other requests keep using local evidence during initialization.
        try:
            engine = _Dense(config)
        except Exception:
            # Never log paths/inputs or reload a broken model on every query.
            engine = None
        with _lock:
            if features is _features and config == _configuration():
                _config, _engine = config, engine
                return _engine
    finally:
        _loading.release()


def prewarm(records):
    """Prime the optional local model at startup without blocking the server.

    Snapshot only eligible record text. Cache invalidation retires this entire
    generation, including work that is still loading the encoder.
    """
    if not _configuration()[0]:
        return None
    with _lock:
        features = _features
    texts = tuple(dict.fromkeys(text for row in records[:_LIMIT] if isinstance(row, dict)
                                and (text := _normalize(row.get("text"), 420))))

    def start():
        engine = _backend(features)
        with _lock:
            if engine is None or engine is not _engine or not engine._enqueue(texts):
                return
        engine._warm()

    worker = threading.Thread(target=start, name="semantic-startup", daemon=True)
    worker.start()
    return worker


def clear_cache():
    """Discard cached features, vectors and all queued work; allow model reload."""
    global _config, _features
    with _lock:
        if _engine is not None:
            _disable(_engine)
        _config = None
        _features.cache_clear()
        # An in-flight request may still finish computing its own features.
        # Its cache cannot be reused or published after a purge.
        _features = lru_cache(maxsize=_LIMIT)(_extract)


def mode():
    """Read-only status. Loading starts at prewarm or the first scoring request."""
    with _lock:
        return "onnx" if _engine is not None and _config == _configuration() else "local"


def scores(query, records):
    """Map each supplied memory ID to semantic evidence in [0, 1]."""
    with _lock:
        features = _features
    query = _normalize(query, 4000)
    rows = []
    out = {}
    origins = {}
    for record in records:
        if not isinstance(record, dict) or not isinstance(record.get("id"), (str, int)):
            continue
        key = record["id"]
        out[key] = 0.0
        text = _normalize(record.get("text"), 420)
        if text:
            rows.append((key, text, _cues(record)))
            source = record.get("source")
            if isinstance(source, (list, tuple)):
                ids = tuple(s for s in source[:12] if isinstance(s, (str, int)))
                if ids:
                    origins[key] = ids
    if not rows or not query:
        return out
    out.update(_local(query, rows, origins, features))
    engine = _backend(features)
    if engine:
        try:
            for key, value in engine.score(query, rows).items():
                out[key] = max(out[key], value)
        except Exception:
            _disable(engine)
    return out
