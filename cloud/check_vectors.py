"""Run inside the optional vector build. Uses synthetic sentences, no user state."""
import os
from pathlib import Path

def main():
    import semantic
    files=Path(__file__).parent/"embeddings"
    os.environ.setdefault("LUNACIA_EMBED_MODEL",str((files/"model.onnx").resolve()))
    os.environ.setdefault("LUNACIA_EMBED_POOLING","cls")
    lines=["我一直想组一支乐队","猫咪听到罐头开盖就过来了","他在练习把中文小说译成法文",
           "我买了一双新跑鞋","我一直盼望能从办公室搬到自家书房工作","前天的草莓蛋糕太甜了","我打算学怎么拍银河和星轨"]
    rows=[{"id":i,"text":x} for i,x in enumerate(lines)]
    for q,n in (("上次买的鞋子合脚吗",3),("文学作品跨语言改写怎么样了",2),("今天终于找到鼓手了",0)):
        values=semantic.scores(q,rows)
        if semantic.mode()!="onnx":
            raise SystemExit("未启用本地向量。请检查模型、分词器路径和 requirements-vectors.txt 依赖。")
        if values[n]<=0 or max(values,key=values.get)!=n:
            raise SystemExit("模型已加载，但样例排序不符合预期。请检查分词器和池化方式。")
        print(q," -> ",lines[n])
    semantic.clear_cache()
    print("本地向量检索验证通过。")

if __name__=="__main__":
    main()
