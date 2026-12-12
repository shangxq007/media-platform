"""CPU-only encoders for the locally approved CLIP model materializations."""
from pathlib import Path
import hashlib
import json
import os
import re
import stat


def _profile_directory(profile):
    directory=Path(profile.get("directory", ""))
    if directory.is_symlink() or not directory.is_dir():
        raise PermissionError("Approved local embedding model is unavailable")
    with os.scandir(directory) as entries:
        pending=[Path(entry.path) for entry in entries]
    while pending:
        path=pending.pop()
        if path.is_symlink():
            raise PermissionError("Approved local embedding model is unavailable")
        if path.is_dir():
            with os.scandir(path) as entries:
                pending.extend(Path(entry.path) for entry in entries)
    return directory


def _weight_digest(path):
    path=Path(path)
    try:
        fd=os.open(path,os.O_RDONLY|getattr(os,"O_NOFOLLOW",0))
    except OSError as failure:
        raise PermissionError("Approved local embedding weights are unavailable") from failure
    try:
        metadata=os.fstat(fd)
        if not stat.S_ISREG(metadata.st_mode):
            raise PermissionError("Approved local embedding weights are unavailable")
        with os.fdopen(fd,"rb") as stream:
            fd=-1
            return hashlib.file_digest(stream,"sha256").hexdigest()
    finally:
        if fd>=0:os.close(fd)


def verify_weights(profile):
    directory=_profile_directory(profile)
    weights=profile.get("weights")
    if not isinstance(weights,dict) or not weights:
        raise PermissionError("Approved local embedding weights are unavailable")
    for member,digest in weights.items():
        if not isinstance(member,str) or not member:
            raise PermissionError("Approved local embedding weights are unavailable")
        relative=Path(member)
        if (relative.is_absolute() or ".." in relative.parts
                or not re.fullmatch(r"[0-9a-f]{64}",str(digest))):
            raise PermissionError("Approved local embedding weights are unavailable")
        path=directory/relative
        current=directory
        for part in relative.parts:
            current=current/part
            if current.is_symlink():
                raise PermissionError("Approved local embedding weights are unavailable")
        if _weight_digest(path)!=digest:
            raise PermissionError("Approved local embedding weights changed")
    return directory


def _text_pipeline(directory):
    settings=json.loads((directory/"sentence_bert_config.json").read_text())
    pooling=json.loads((directory/"1_Pooling/config.json").read_text())
    dense=json.loads((directory/"2_Dense/config.json").read_text())
    if (settings.get("max_seq_length")!=128 or settings.get("do_lower_case") is not False
            or pooling.get("pooling_mode_mean_tokens") is not True
            or any(pooling.get(key) is not False for key in
                   ("pooling_mode_cls_token","pooling_mode_max_tokens","pooling_mode_mean_sqrt_len_tokens"))
            or dense!={"in_features":768,"out_features":512,"bias":False,
                       "activation_function":"torch.nn.modules.linear.Identity"}):
        raise ValueError("Approved multilingual embedding pipeline configuration changed")
    return settings


def encode_images(profile,images,batch_size=4):
    """Return normalized CLIP ViT-B/32 image features using pinned local weights."""
    import numpy as np
    import torch
    import torch.nn.functional as functional
    from transformers import CLIPImageProcessor, CLIPModel

    directory=verify_weights(profile)
    model_directory=directory/"0_CLIPModel"
    if model_directory.is_symlink() or not model_directory.is_dir() or not images:
        raise PermissionError("Approved local image encoder is unavailable")
    torch.set_num_threads(2)
    processor=CLIPImageProcessor.from_pretrained(model_directory,local_files_only=True)
    model=CLIPModel.from_pretrained(model_directory,local_files_only=True,
                                    trust_remote_code=False,use_safetensors=True).to("cpu").eval()
    outputs=[]
    with torch.inference_mode():
        for start in range(0,len(images),batch_size):
            inputs=processor(images=images[start:start+batch_size],return_tensors="pt")
            encoded=model.get_image_features(pixel_values=inputs["pixel_values"].to("cpu"))
            features=encoded.pooler_output if hasattr(encoded,"pooler_output") else encoded
            features=functional.normalize(features.float(),p=2,dim=-1)
            outputs.append(features.cpu().numpy().astype(np.float32,copy=False))
    matrix=np.concatenate(outputs,axis=0)
    if matrix.ndim!=2 or matrix.shape!=(len(images),512) or not np.isfinite(matrix).all():
        raise ValueError("Pinned image encoder returned an invalid embedding matrix")
    return matrix


def encode_text(profile,text):
    """Return normalized multilingual DistilBERT mean-pooling projections."""
    import numpy as np
    import torch
    import torch.nn.functional as functional
    from safetensors.torch import load_file
    from transformers import AutoModel, AutoTokenizer

    directory=verify_weights(profile)
    settings=_text_pipeline(directory)
    torch.set_num_threads(2)
    tokenizer=AutoTokenizer.from_pretrained(directory,local_files_only=True,
                                             trust_remote_code=False,use_fast=True,
                                             do_lower_case=settings["do_lower_case"])
    model=AutoModel.from_pretrained(directory,local_files_only=True,
                                    trust_remote_code=False,use_safetensors=True).to("cpu").eval()
    dense_state=load_file(str(directory/"2_Dense/model.safetensors"),device="cpu")
    weight=dense_state.get("linear.weight")
    if weight is None or tuple(weight.shape)!=(512,768) or set(dense_state)!={"linear.weight"}:
        raise ValueError("Pinned multilingual projection weights are invalid")
    tokens=tokenizer([text],padding=True,truncation=True,max_length=settings["max_seq_length"],
                     return_tensors="pt")
    with torch.inference_mode():
        hidden=model(**{key:value.to("cpu") for key,value in tokens.items()}).last_hidden_state
        mask=tokens["attention_mask"].to("cpu").unsqueeze(-1).to(hidden.dtype)
        pooled=(hidden*mask).sum(dim=1)/mask.sum(dim=1).clamp(min=1e-9)
        projected=functional.linear(pooled,weight)
        encoded=functional.normalize(projected.float(),p=2,dim=-1)
    vector=encoded[0].cpu().numpy().astype(np.float32,copy=False)
    if vector.shape!=(512,) or not np.isfinite(vector).all():
        raise ValueError("Pinned multilingual encoder returned an invalid embedding")
    return vector
