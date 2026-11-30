<script setup>
import { ref } from "vue";
import { request, upload } from "../../utils/request";

// 独立发布页：从家庭圈顶部「＋」进入，发布成功或点返回都回到列表页。
const form = ref({ title: "", body: "" });
const images = ref([]); // { tempFilePath, id }
const publishing = ref(false);

function goBack() {
  uni.navigateBack();
}

function chooseImages() {
  if (publishing.value) return;
  const remain = 9 - images.value.length;
  if (remain <= 0) return uni.showToast({ title: "最多 9 张图片", icon: "none" });
  uni.chooseImage({
    count: remain,
    sizeType: ["compressed"],
    success: res => {
      if (!publishing.value) images.value.push(...res.tempFilePaths.slice(0, remain).map(p => ({ tempFilePath: p })));
    }
  });
}

function removeImage(index) {
  if (publishing.value) return;
  images.value.splice(index, 1);
}

async function publish() {
  if (publishing.value) return;
  const title = form.value.title.trim();
  const body = form.value.body.trim();
  if (!title || !body) return uni.showToast({ title: "标题和内容不能为空", icon: "none" });
  publishing.value = true;
  try {
    const fileIds = [];
    for (const image of images.value) {
      // 发布失败后重试时复用成功上传的照片。
      if (!image.id) image.id = (await upload("/files", image.tempFilePath, { visibility: "FAMILY" })).id;
      fileIds.push(image.id);
    }
    await request("/dynamics", {
      method: "POST",
      data: { title, body, visibility: "FAMILY", fileIds: fileIds.length ? fileIds.join(",") : undefined }
    });
    uni.showToast({ title: "已发布", icon: "none" });
    setTimeout(() => uni.navigateBack(), 400);
  } catch (error) {
    uni.showToast({ title: error.message || "发布失败", icon: "none" });
  } finally {
    publishing.value = false;
  }
}
</script>

<template>
  <view class="publish-page">
    <view class="nav">
      <text class="nav-back" role="button" aria-label="返回" @click="goBack">←</text>
      <text class="nav-title">发布动态</text>
      <view class="nav-spacer" />
    </view>

    <view class="form card">
      <input v-model="form.title" :disabled="publishing" class="input" maxlength="120" placeholder="动态标题（必填）" />
      <textarea v-model="form.body" :disabled="publishing" class="textarea" maxlength="10000" placeholder="分享这一刻…（必填）" :auto-height="true" />
      <view class="image-picker">
        <view v-for="(image, index) in images" :key="index" class="thumb-wrap">
          <image :src="image.tempFilePath" class="thumb" mode="aspectFill" />
          <text class="thumb-remove" @click="removeImage(index)">×</text>
        </view>
        <view v-if="images.length < 9" class="thumb-add" @click="chooseImages">＋</view>
      </view>
      <text class="hint">发布后全家可见，最多配 9 张图片。</text>
      <button class="primary" :loading="publishing" :disabled="publishing" @click="publish">发布动态</button>
    </view>
  </view>
</template>

<style scoped>
.publish-page{min-height:100vh;background:linear-gradient(180deg,#EAF2FF,#F7FAFF);padding:0 32rpx 48rpx;box-sizing:border-box}
.nav{display:flex;align-items:center;justify-content:space-between;padding:24rpx 0}
.nav-back{font-size:40rpx;line-height:1;color:#4F7DC6;padding:4rpx 16rpx}
.nav-title{font-size:32rpx;font-weight:650;color:#142B53}
.nav-spacer{width:96rpx}
.card{background:rgba(255,255,255,.54);border:1px solid rgba(255,255,255,.8);border-radius:30px;padding:32rpx;box-shadow:0 10px 30px rgba(134,187,255,.22);backdrop-filter:blur(20px);display:flex;flex-direction:column;gap:20rpx}
.input{height:84rpx;padding:0 24rpx;background:rgba(255,255,255,.72);border:1px solid rgba(255,255,255,.8);border-radius:30px;box-sizing:border-box;color:#142B53}
.textarea{width:100%;min-height:280rpx;padding:20rpx 24rpx;background:rgba(255,255,255,.72);border:1px solid rgba(255,255,255,.8);border-radius:20px;box-sizing:border-box;color:#142B53}
.image-picker{display:flex;flex-wrap:wrap;gap:16rpx}
.thumb-wrap{position:relative}
.thumb{width:150rpx;height:150rpx;border-radius:12rpx;background:var(--c-surface-2)}
.thumb-remove{position:absolute;top:-12rpx;right:-12rpx;width:40rpx;height:40rpx;line-height:36rpx;text-align:center;background:var(--c-danger);color:#fff;border-radius:50%;font-size:28rpx}
.thumb-add{width:150rpx;height:150rpx;line-height:150rpx;text-align:center;background:var(--c-surface-2);color:var(--family-muted);border:1px dashed var(--family-border);border-radius:12rpx;font-size:56rpx}
.hint{font-size:22rpx;color:var(--family-muted)}
.primary{margin-top:8rpx;background:#4F7DC6;color:#F4F7FF;border-radius:30px;border:1px solid rgba(255,255,255,.8);box-shadow:0 8px 20px rgba(134,187,255,.45)}
</style>
