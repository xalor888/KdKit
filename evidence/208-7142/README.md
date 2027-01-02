# 2.0.8（快对 7.14.2 / 1930）下载视频找不到修复实测证据（2027-01-02）

## 用户反馈与根因

用户问：「他下载的视频到哪里去了？为什么找不到？」实测与查日志找到两个叠加原因：

1. **存成了 `.ts` 而非 `.mp4`**：2.0.7 把 HLS 分片直接拼成 `Movies/KdKit/kdkit_<时间戳>.ts`，以 `video/mp2t` 写入。
   - 目录在 `Movies/KdKit`（不在 `DCIM`/`Camera` 也不在 `Download`）。
   - Android `MediaStore` 对 `.ts` 不解析时长与宽高（实测 `duration=NULL, width=NULL, height=NULL`），
     小米/HyperOS 相册、文件管理「视频」分类、Google Photos 视频流会过滤这类条目（实测 Google Photos 直接找不到）。
2. **修复重封装时又被自家 `AntiDetect` 误拦**：2.0.8 加了 TS→MP4 无损重封装后，第一次在宿主里跑发现仍回退 `.ts`。
   logcat 实锤：`AntiDetect: filtered File.isFile /data/user/0/com.kuaiduizuoye.scan/cache/vedl/kdkit_...ts`——
   `AntiDetect` 的 `PATH_MARKS` 含 `"kdkit"`，把模块自己临时缓存文件的 `isFile()` 也回答成了 `false`。

## 修复

- 新增 `TsDemuxer`（纯 Kotlin MPEG-TS/PES/H.264 SPS/AAC ADTS 解封装）+ `TsMp4Muxer`（`MediaMuxer` 无损重封装）+ `Mp4Ctts`（补 `ctts` B 帧显示时间表）。
  - AOSP 源码核实并真机验证：`MediaMuxer` 视频样本传 `00 00 00 01` 分隔的 Annex-B（其内部 `getNextNALUnit` 按 `00 00 01` 扫描；传 4 字节长度前缀会触发 size_t 下溢 SIGABRT）；`csd-0`/`csd-1` 分别传带起始码的 SPS/PPS。
  - `MediaAdapter` 把 `presentationTimeUs` 同时当 PTS/DTS，故先按解码 DTS 单调写入 `stts`，`stop()` 后往 `moov`（位于文件末尾，`mdat` 之前）的 `stbl` 插入 `ctts`（version 1 有符号偏移），`stco` 偏移不受影响。
- 新增 `AntiDetect.runUnfiltered`（`ThreadLocal` 深度计数）包裹 `saveSegments`，仅豁免模块自身线程，宿主风控在其它线程仍照常过滤。
- 若流非 H.264/AAC 等无法重封装才回退 `.ts`，Toast 明确写出「文件管理进 Movies/KdKit 打开 <文件名>」。

## 真模拟器实测结果（LSPatch 7.14.2 内嵌 2.0.8）

1. **50 秒完整含 B 帧流（H.264 High 1920x1080 60fps + AAC，源 TS 前置 188 字节非 TS 垃圾）**：
   - `TsMp4Muxer` 输出 3000 个视频样本 + 2147 个音频 AAC 帧，`MediaExtractor` 读出双轨 `durUs=50,000,000`、`hasCsd0=true`、`1920x1080`。
   - `ffprobe -count_frames` = **3000**；`ffmpeg -fps_mode passthrough -f framemd5` 对比源 TS 解码帧：**3000/3000 帧在相同显示顺序下逐帧 MD5 完全一致（无损、无重编码、B 帧顺序精确）**。
2. **端到端真实点击「下载视频」按钮**（搜题历史 → `25x4+18` 解答页 → 相似题讲解卡片 `01:49` → `VideoPlayerActivity`）：
   - 落盘文件：`/sdcard/Movies/KdKit/kdkit_1798858977513.mp4`（854,518 字节）。
   - MediaStore 查询：`mime_type=video/mp4, duration=37519, width=1920, height=1080`（时长宽高全部正常索引）。
   - 解码校验：视频 `750` 帧、音频 `1755` 帧全部解码写出，退出码 0、`stderr=0`。
   - 相册可见可播：Google Photos 首页直接出现 **`KdKit` 相册（封面角标 `0:37`）**（`gallery_list_208.png`）；点开后 `HostPhotoPagerActivity` 直接渲染视频画面，隔 3 秒截图画面推进到「分析：如果算式中既有乘除法…」（`gallery_play_208.png` → `gallery_play_208_later.png`）。

## 测试与门禁

- 全部 **240 个 JVM 单测通过**（新增 `TsDemuxerTest` 5 项含前置垃圾+碎块流式一致性、`Mp4CttsTest` 1 项、`AntiDetectOwnCallTest` 3 项含跨线程隔离验证）。
- 静态门禁：`check_feature_parity.py`（55/55）、`check_hook_targets.py`（234/234 resolved）、`check_hook_signatures.py`（187/188 吻合，0 不符）、`check_hook_callers.py`（0 无调用方）、`hostmap_fingerprint.py`（41/41）、hook result types / gate defaults / writer prefixes / hook gated / gate predicate / fake tests 全部通过，`capture_schema` + `test_doc_counts` 46 项通过，`check_vexplain_gate2.mjs` 通过。
- 测试完成后模拟器已彻底关闭（`qemu-system` 进程为 0），释放内存。
