<script setup>
import { computed, reactive, ref, watch } from "vue";
import { ElMessage } from "element-plus";
import { login, register, confirmReset } from "../api/auth";
import BrandMark from "../components/BrandMark.vue";

const emit = defineEmits(["authenticated"]);
const mode = ref("login"); // login | register | reset
const submitting = ref(false);

const form = ref({ phone: "", password: "" });
const registerForm = ref({ phone: "", inviteCode: "", password: "", confirmation: "", displayName: "" });
const resetForm = ref({ phone: "", code: "", password: "", confirmation: "" });

/** 字段级错误：提交与失焦时写入具体字段，让用户一眼看到错在哪里，而不是只弹一个顶部提示。 */
const errors = reactive({ login: {}, register: {}, reset: {} });
function clearErrors(kind) { errors[kind] = {}; }
const PHONE_RE = /^1\d{10}$/;
function passwordIssues(password) {
  const issues = [];
  if (password.length < 12 || password.length > 64) issues.push("12 至 64 个字符");
  if (new TextEncoder().encode(password).length > 72) issues.push("中文密码不超过 72 字节");
  return issues;
}
const passwordRules = computed(() => {
  const password = mode.value === "register" ? registerForm.value.password : resetForm.value.password;
  const issues = passwordIssues(password);
  return [
    { label: "12–64 个字符", ok: password.length >= 12 && password.length <= 64 },
    { label: "不超过 72 字节", ok: !issues.includes("中文密码不超过 72 字节"), show: password.length > 0 },
    { label: "两次输入一致", ok: !!password && password === (mode.value === "register" ? registerForm.value.confirmation : resetForm.value.confirmation), show: !!(mode.value === "register" ? registerForm.value.confirmation : resetForm.value.confirmation) }
  ];
});

function switchMode(next) {
  if (mode.value === next) return;
  mode.value = next;
  clearErrors("login"); clearErrors("register"); clearErrors("reset");
  registerForm.value = { phone: "", inviteCode: "", password: "", confirmation: "", displayName: "" };
  resetForm.value = { phone: "", code: "", password: "", confirmation: "" };
}
watch(() => form.value.phone, () => { delete errors.login.phone; });
watch(() => form.value.password, () => { delete errors.login.password; });

async function submit() {
  if (submitting.value) return;
  clearErrors("login");
  if (!PHONE_RE.test(form.value.phone)) errors.login.phone = "请输入 11 位手机号";
  if (!form.value.password) errors.login.password = "请输入密码";
  if (Object.keys(errors.login).length) return;
  submitting.value = true;
  try {
    await login(form.value);
    form.value.password = "";
    emit("authenticated");
  } catch (error) {
    errors.login.password = error.message || "登录失败，请检查手机号与密码";
  } finally {
    submitting.value = false;
  }
}

async function submitRegister() {
  if (submitting.value) return;
  clearErrors("register");
  const body = registerForm.value;
  if (!PHONE_RE.test(body.phone)) errors.register.phone = "请输入 11 位手机号";
  if (!body.inviteCode.trim()) errors.register.inviteCode = "请填写管理员发放的邀请码";
  const issues = passwordIssues(body.password);
  if (issues.length) errors.register.password = "密码需满足：" + issues.join("、");
  if (body.password !== body.confirmation) errors.register.confirmation = "两次输入的密码不一致";
  if (Object.keys(errors.register).length) return;
  submitting.value = true;
  try {
    await register({
      phone: body.phone,
      inviteCode: body.inviteCode.trim().toUpperCase(),
      password: body.password,
      displayName: body.displayName.trim() || undefined,
      client: "admin"
    });
    registerForm.value = { phone: "", inviteCode: "", password: "", confirmation: "", displayName: "" };
    ElMessage.success("注册成功，已自动进入");
    emit("authenticated");
  } catch (error) {
    errors.register.inviteCode = error.message || "注册失败，请检查邀请码";
  } finally {
    submitting.value = false;
  }
}

/** 凭手机号 + 管理员发放的一次性重置码自助设置新密码。 */
async function submitResetConfirm() {
  if (submitting.value) return;
  clearErrors("reset");
  if (!PHONE_RE.test(resetForm.value.phone)) errors.reset.phone = "请输入 11 位手机号";
  if (!resetForm.value.code.trim()) errors.reset.code = "请输入管理员发放的重置码";
  const issues = passwordIssues(resetForm.value.password);
  if (issues.length) errors.reset.password = "密码需满足：" + issues.join("、");
  if (resetForm.value.password !== resetForm.value.confirmation) errors.reset.confirmation = "两次输入的密码不一致";
  if (Object.keys(errors.reset).length) return;
  submitting.value = true;
  try {
    await confirmReset({ phone: resetForm.value.phone, code: resetForm.value.code.trim().toUpperCase(), password: resetForm.value.password });
    mode.value = "login";
    resetForm.value = { phone: "", code: "", password: "", confirmation: "" };
    ElMessage.success("密码已重置，请用新密码登录");
  } catch (error) {
    errors.reset.code = error.message || "重置失败，请检查手机号与重置码";
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <main class="login-shell">
    <section class="book mf-rise">
      <!-- 右：登记（表单优先，窄屏时排在最前） -->
      <section class="page page--right">
        <div class="mobile-brand"><BrandMark :size="20" /><strong>一起 · 家庭空间</strong></div>
        <div class="tabs" role="tablist">
          <button type="button" role="tab" :class="{ on: mode === 'login' }" :aria-selected="mode === 'login'" @click="switchMode('login')">登录</button>
          <button type="button" role="tab" :class="{ on: mode === 'register' }" :aria-selected="mode === 'register'" @click="switchMode('register')">注册</button>
          <button type="button" role="tab" :class="{ on: mode === 'reset' }" :aria-selected="mode === 'reset'" @click="switchMode('reset')">找回密码</button>
        </div>
        <h2>{{ mode === "login" ? "登 录" : mode === "register" ? "注 册" : "找回密码" }}</h2>
        <p class="hint">
          {{ mode === "login" ? "用管理员给你开的账号进来。" : mode === "register" ? "向管理员要一枚邀请码，填进来才能开账号。" : "向管理员申请一次性重置码，自助设置新密码。" }}
        </p>

        <!-- 登录 -->
        <el-form v-if="mode === 'login'" label-position="top" @submit.prevent="submit">
          <el-form-item label="手机号" :error="errors.login.phone">
            <el-input v-model="form.phone" inputmode="tel" autocomplete="username" maxlength="11" placeholder="11 位手机号" />
          </el-form-item>
          <el-form-item label="密码" :error="errors.login.password">
            <el-input v-model="form.password" type="password" show-password autocomplete="current-password" maxlength="64" placeholder="账号密码" />
          </el-form-item>
          <el-button native-type="submit" type="primary" :loading="submitting" class="submit-button">进入</el-button>
        </el-form>

        <!-- 注册 -->
        <el-form v-else-if="mode === 'register'" label-position="top" @submit.prevent="submitRegister">
          <el-form-item label="邀请码" required :error="errors.register.inviteCode">
            <el-input v-model="registerForm.inviteCode" maxlength="24" placeholder="如 FAM-7K2M-QX4P" />
          </el-form-item>
          <el-form-item label="手机号" required :error="errors.register.phone">
            <el-input v-model="registerForm.phone" inputmode="tel" autocomplete="username" maxlength="11" placeholder="11 位手机号" />
          </el-form-item>
          <el-form-item label="昵称">
            <el-input v-model="registerForm.displayName" maxlength="32" placeholder="选填，默认「家庭成员」" />
          </el-form-item>
          <el-form-item label="密码" required :error="errors.register.password">
            <el-input v-model="registerForm.password" type="password" show-password autocomplete="new-password" maxlength="64" placeholder="12 至 64 位" />
          </el-form-item>
          <el-form-item label="确认密码" required :error="errors.register.confirmation">
            <el-input v-model="registerForm.confirmation" type="password" show-password autocomplete="new-password" maxlength="64" placeholder="再输一次" />
          </el-form-item>
          <ul class="password-rules">
            <li v-for="rule in passwordRules" :key="rule.label" v-show="rule.show !== false" :class="{ ok: rule.ok }">
              <span>{{ rule.ok ? "✓" : "○" }}</span>{{ rule.label }}
            </li>
          </ul>
          <el-button native-type="submit" type="primary" :loading="submitting" class="submit-button">注册并进入</el-button>
        </el-form>

        <!-- 找回密码 -->
        <el-form v-else label-position="top" @submit.prevent="submitResetConfirm">
          <el-form-item label="手机号" :error="errors.reset.phone">
            <el-input v-model="resetForm.phone" inputmode="tel" autocomplete="username" maxlength="11" placeholder="注册时使用的手机号" />
          </el-form-item>
          <el-form-item label="重置码" :error="errors.reset.code">
            <el-input v-model="resetForm.code" maxlength="24" placeholder="管理员发放的一次性重置码" />
          </el-form-item>
          <el-form-item label="新密码" :error="errors.reset.password">
            <el-input v-model="resetForm.password" type="password" show-password autocomplete="new-password" maxlength="64" placeholder="12 至 64 位" />
          </el-form-item>
          <el-form-item label="确认新密码" :error="errors.reset.confirmation">
            <el-input v-model="resetForm.confirmation" type="password" show-password autocomplete="new-password" maxlength="64" placeholder="再输一次" />
          </el-form-item>
          <ul class="password-rules">
            <li v-for="rule in passwordRules" :key="rule.label" v-show="rule.show !== false" :class="{ ok: rule.ok }">
              <span>{{ rule.ok ? "✓" : "○" }}</span>{{ rule.label }}
            </li>
          </ul>
          <el-button native-type="submit" type="primary" :loading="submitting" class="submit-button">设置新密码</el-button>
        </el-form>
        <small>{{ mode === "login" ? "仅限家庭成员 · 注册请向管理员索取邀请码" : mode === "register" ? "邀请码由管理员发放，只可用一次，错码无法注册" : "重置码由管理员发放，仅一次有效；设置新密码后所有设备需重新登录" }}</small>
      </section>

      <!-- 左：品牌故事（窄屏时移到表单之后） -->
      <aside class="page page--left">
        <header class="brand">
          <BrandMark :size="26" class="brand-glyph" />
          <strong>一起 · 家庭空间</strong>
        </header>
        <div class="copy">
          <span class="stamp">家 庭 簿 · 扉 页</span>
          <h1>家里的事，<br />记在<em class="circled">同一个本子</em>上。</h1>
          <p class="sub">把时间，留给家人。日程、相册、档案——全家的零碎事，摊开就在这一页。</p>
        </div>

        <!-- 手绘线稿：一栋小房子 -->
        <svg class="sketch" viewBox="0 0 300 190" fill="none" stroke="#86BBFF" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M197 46 l0.8 -19 l15 0.8 l-0.9 21" />
          <path d="M50 97 C 84 68, 118 43, 149 27 C 182 45, 216 71, 251 101" />
          <path d="M64 95 C 92 71, 121 49, 148 34 C 173 49, 202 72, 232 98" />
          <path d="M75 91 C 75 115, 75.3 139, 75.7 162 C 126 163.5, 178 163.4, 227 161.8 C 227.3 139, 227.6 116, 227.8 94" />
          <path d="M136 162 C 136.3 148, 136.7 135, 137.2 124 C 146.6 119.4, 158 119.6, 166.6 124 C 167.1 135, 167.5 148, 167.8 162" />
          <circle cx="158.4" cy="140" r="1.6" fill="#86BBFF" stroke="none" />
          <rect x="95" y="109" width="25" height="25" rx="2.5" />
          <path d="M107.5 109.6 v23.6 M95.6 121.5 h23.8" />
          <path d="M205 15 c-5 -4, -3.5 -9, 1.6 -11.5" />
          <circle cx="266" cy="38" r="11" />
          <path d="M266 20.5 v-5.5 M266 55.5 v5.5 M283.5 38 h5.5 M248.5 38 h-5.5 M278.5 25.5 l4 -4 M253.5 50.5 l-4 4 M278.5 50.5 l4 4 M253.5 25.5 l-4 4" stroke-width="1.8" />
          <path d="M42 165 c 56 6, 118 5.5, 216 -1.5" />
          <path d="M56 164.5 c -1 -9, 4 -14.5, 12 -16.5 M55.6 164.6 c -8.5 -6.5, -15.5 -7.5, -22 -5.5" />
        </svg>

        <ul class="ledger">
          <li><i>壹</i><span class="item">日程与提醒</span><span class="dots"></span><em>先看今天</em></li>
          <li><i>贰</i><span class="item">照片与纪念</span><span class="dots"></span><em>常回来翻翻</em></li>
          <li><i>叁</i><span class="item">成员与档案</span><span class="dots"></span><em>只给自家人</em></li>
        </ul>
      </aside>
    </section>
  </main>
</template>

<style scoped>
.login-shell {
  min-height: 100vh;
  display: grid;
  place-items: center;
  padding: 44px 28px;
  background: transparent;
}

/* ——— 整册纸面 ——— */
.book {
  display: grid;
  grid-template-columns: 1.12fr 0.88fr;
  width: min(1000px, 100%);
  background: var(--liquid-surface);
  border: var(--liquid-outline);
  border-radius: var(--liquid-radius);
  overflow: hidden;
  box-shadow: 0 16px 40px rgba(134, 187, 255, .35);
  backdrop-filter: blur(var(--liquid-blur));
  -webkit-backdrop-filter: blur(var(--liquid-blur));
}

.page--left {
  padding: 38px 40px 34px;
  display: flex;
  flex-direction: column;
  background: rgba(20, 43, 83, .72);
  color: #F4F7FF;
}

.brand {
  display: flex;
  align-items: center;
  gap: 9px;
  font-size: 15px;
  color: #F4F7FF;
  letter-spacing: 0.02em;
}
.brand-glyph { color: var(--c-primary-deep); }
.mobile-brand { display: none; }

/* 印章式小标签 */
.stamp {
  display: inline-block;
  align-self: flex-start;
  margin-top: 34px;
  padding: 3px 10px;
  font-family: var(--font-display);
  font-size: 13px;
  letter-spacing: 0.18em;
  color: #86BBFF;
  border: 1px solid rgba(134, 187, 255, .8);
  border-radius: 30px;
  transform: none;
  opacity: 0.9;
}

.copy h1 {
  margin: 18px 0 12px;
  font-family: var(--font-display);
  font-size: 37px;
  line-height: 1.5;
  font-weight: 700;
  color: #F4F7FF;
  letter-spacing: 0.01em;
}
/* 手绘波浪线强调 */
.circled {
  font-style: normal;
  padding-bottom: 8px;
  background: url("data:image/svg+xml;utf8,<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 80 10' preserveAspectRatio='none'><path d='M2 6 Q 12 1 22 6 T 42 6 T 62 6 T 78 5' fill='none' stroke='%2386BBFF' stroke-width='3' stroke-linecap='round'/></svg>") no-repeat bottom / 100% 9px;
}
.sub {
  margin: 0;
  color: #CFEFFF;
  font-size: 13.5px;
  line-height: 1.9;
}

.sketch {
  width: 250px;
  margin: 18px auto 6px;
  opacity: 0.92;
}

/* 账本式条目：数字 + 点线 + 批注 */
.ledger {
  margin: auto 0 0;
  padding: 14px 0 0;
  list-style: none;
  border-top: 1px solid rgba(255, 255, 255, .28);
}
.ledger li {
  display: flex;
  align-items: baseline;
  gap: 10px;
  padding: 7px 0;
  font-size: 13px;
  color: #F4F7FF;
}
.ledger i {
  font-family: var(--font-display);
  font-style: normal;
  font-size: 12px;
  color: #86BBFF;
  border: 1px solid rgba(134, 187, 255, .7);
  border-radius: 30px;
  padding: 0 4px;
  line-height: 1.5;
}
.ledger .item { letter-spacing: 0.04em; }
.ledger .dots {
  flex: 1;
  border-bottom: 2px dotted rgba(255, 255, 255, .35);
  transform: translateY(-3px);
}
.ledger em { font-style: normal; color: #CFEFFF; font-size: 12px; }

/* ——— 中缝缝线 ——— */
.page--right {
  position: relative;
  border-left: 1px solid rgba(255, 255, 255, .45);
}
.page--right::before { content: none; }

/* ——— 右页：登记 ——— */
.page--right {
  padding: 44px 42px 34px;
  display: flex;
  flex-direction: column;
  justify-content: center;
}
.page--right h2 {
  margin: 0 0 6px;
  font-family: var(--font-display);
  font-size: 26px;
  font-weight: 700;
  letter-spacing: 0.34em;
  color: var(--c-ink);
}
.hint { margin: 0 0 26px; color: var(--c-muted); font-size: 13px; line-height: 1.7; }
/* 登录 / 注册 / 找回密码切换：账本页签 */
.tabs { display: flex; gap: 8px; margin-bottom: 20px; flex-wrap: wrap; }
.tabs button {
  appearance: none; cursor: pointer;
  padding: 8px 18px; font-size: 14px; letter-spacing: 0.08em; color: #4F7DC6;
  border: 1px solid rgba(255, 255, 255, .8); border-radius: 30px;
  background: rgba(255, 255, 255, .54);
  transition: color 200ms var(--e-out), background 200ms var(--e-out);
}
.tabs button:hover { color: #142B53; }
.tabs button.on { color: #F4F7FF; background: #4F7DC6; box-shadow: 0 8px 20px rgba(134, 187, 255, .45); }
.submit-button {
  width: 100%;
  height: 46px;
  margin-top: 8px;
  font-size: 15px;
  letter-spacing: 0.2em;
  border-radius: 30px;
}
.back-link { width: 100%; margin-top: 4px; }
.password-rules { list-style: none; margin: 0 0 12px; padding: 0; display: flex; flex-wrap: wrap; gap: 6px 14px; }
.password-rules li { font-size: 12px; color: var(--c-muted); }
.password-rules li.ok { color: #5f8f74; }
.password-rules li span { display: inline-block; width: 14px; }
.page--right > small {
  display: block;
  margin-top: 22px;
  text-align: center;
  color: var(--c-muted);
  font-size: 12px;
  letter-spacing: 0.06em;
}

@media (max-width: 900px) {
  .login-shell { padding: 24px 14px; }
  .book { grid-template-columns: 1fr; }
  /* 表单优先：登录/注册表单排在首屏，品牌故事移到其后并压缩。 */
  .page--right { order: 1; padding: 26px 24px 30px; border-left: 0; border-radius: var(--liquid-radius) var(--liquid-radius) 0 0; }
  .page--left { order: 2; min-height: 0; padding: 24px; border-radius: 0 0 var(--liquid-radius) var(--liquid-radius); }
  .mobile-brand { display: flex; align-items: center; gap: 8px; margin-bottom: 16px; font-size: 15px; color: var(--c-ink); }
  .stamp { margin-top: 22px; }
  .copy h1 { font-size: 29px; }
  .sketch { display: none; }
  .ledger { margin-top: 18px; }
}
</style>
