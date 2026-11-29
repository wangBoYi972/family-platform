<script setup>
import { computed, onMounted, ref } from "vue";
import { request } from "../api/request";
import { localDate } from "../../../shared/tasks.mjs";

const emit = defineEmits(["navigate"]);
const loading = ref(false), error = ref("");
const stats = ref({ total: 0, pending: 0, completed: 0, overdue: 0 });
const tasks = ref([]), events = ref([]), notices = ref([]), members = ref([]);
const today = ref(localDate());

const todayTasks = computed(() => tasks.value.filter(t => t.status !== "COMPLETED" && t.deadline && t.deadline <= today.value));
const upcomingEvents = computed(() => {
  const prefix = today.value.slice(0, 7);
  return events.value.filter(e => e.eventDate?.startsWith(prefix) || e.yearly).slice(0, 4);
});
const dateCaption = computed(() => {
  const [, m, d] = today.value.split("-");
  const week = "日一二三四五六"[new Date(today.value + "T00:00:00").getDay()];
  return `${Number(m)} 月 ${Number(d)} 日 · 星期${week}`;
});

async function load() {
  loading.value = true;
  error.value = "";
  try {
    const [s, taskList, calendar, noticeList, memberList] = await Promise.all([
      request("/tasks/stats"),
      request("/tasks?size=50"),
      request("/calendar?size=50"),
      request("/notices?size=50"),
      request("/users/members")
    ]);
    stats.value = s;
    tasks.value = taskList;
    events.value = calendar;
    notices.value = noticeList;
    members.value = memberList;
  } catch (e) {
    error.value = e.message || "概览加载失败";
  } finally { loading.value = false; }
}
function go(view) { emit("navigate", view); }
onMounted(load);
</script>

<template>
  <section class="home" v-loading="loading">
    <div class="page-heading">
      <div>
        <p class="eyebrow">一起 · 家庭空间</p>
        <h1>今天，家里有什么事？</h1>
        <div class="mf-rule"></div>
        <p class="subtitle">{{ dateCaption }} · 一眼看清待办、安排与家人。</p>
      </div>
      <el-button type="primary" class="create-button" @click="go('任务')">去安排任务</el-button>
    </div>

    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />

    <div class="hero-grid">
      <button class="hero-card hero-card--task mf-card mf-press" @click="go('任务')">
        <span class="hero-icon">✓</span>
        <strong>{{ todayTasks.length }}</strong>
        <span>今天待处理</span>
        <small>{{ stats.overdue ? `其中 ${stats.overdue} 件已逾期` : "暂无逾期" }}</small>
      </button>
      <button class="hero-card mf-card mf-press" @click="go('日历')">
        <span class="hero-icon">▦</span>
        <strong>{{ upcomingEvents.length }}</strong>
        <span>本月安排</span>
        <small>日程与纪念日</small>
      </button>
      <button class="hero-card mf-card mf-press" @click="go('通知')">
        <span class="hero-icon">▤</span>
        <strong>{{ notices.length }}</strong>
        <span>家庭公告</span>
        <small>最近发布</small>
      </button>
      <button class="hero-card mf-card mf-press" @click="go('成员')">
        <span class="hero-icon">◍</span>
        <strong>{{ members.length }}</strong>
        <span>家庭成员</span>
        <small>查看与授权</small>
      </button>
    </div>

    <div class="columns">
      <section class="panel mf-card">
        <div class="panel-head"><h2>近期任务</h2><el-button text @click="go('任务')">全部</el-button></div>
        <el-empty v-if="!todayTasks.length" description="今天没有到期待办" :image-size="60" />
        <ul v-else class="quick-list">
          <li v-for="task in todayTasks.slice(0, 6)" :key="task.id">
            <span class="quick-title">{{ task.title }}</span>
            <span class="quick-meta">{{ task.assigneeName || "未指派" }} · {{ task.deadline === today ? "今天" : task.deadline }}</span>
          </li>
        </ul>
      </section>
      <section class="panel mf-card">
        <div class="panel-head"><h2>近期安排</h2><el-button text @click="go('日历')">全部</el-button></div>
        <el-empty v-if="!upcomingEvents.length" description="本月暂无安排" :image-size="60" />
        <ul v-else class="quick-list">
          <li v-for="event in upcomingEvents" :key="event.id">
            <span class="quick-title">{{ event.title }}</span>
            <span class="quick-meta">{{ event.eventDate }}{{ event.yearly ? " · 每年" : "" }}</span>
          </li>
        </ul>
      </section>
    </div>
  </section>
</template>

<style scoped>
.home { max-width: 1100px; }
.page-heading { display: flex; align-items: flex-start; justify-content: space-between; gap: 24px; }
.eyebrow { margin: 0 0 14px; color: var(--c-primary); font-size: 15px; letter-spacing: .24em; }
.page-heading h1 { font-size: 44px; margin: 0; font-weight: 500; letter-spacing: .03em; }
.subtitle { margin: 18px 0 0; color: var(--c-ink-2); font-size: 15px; }
.create-button { border-radius: 30px; padding: 0 22px; height: 46px; }
.hero-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 16px; margin: 36px 0 28px; }
.hero-card { position: relative; display: flex; flex-direction: column; align-items: flex-start; gap: 6px; padding: 22px; text-align: left; cursor: pointer; border-radius: 30px; }
.hero-card .hero-icon { position: absolute; right: 18px; top: 16px; font-size: 18px; color: var(--c-primary); }
.hero-card strong { font-family: var(--font-display); font-size: 40px; font-weight: 500; line-height: 1; color: var(--c-ink); }
.hero-card > span:not(.hero-icon) { font-size: 15px; color: var(--c-ink); font-weight: 500; }
.hero-card small { font-size: 12px; color: var(--c-muted); }
.hero-card--task strong { color: var(--c-danger); }
.columns { display: grid; grid-template-columns: 1fr 1fr; gap: 16px; }
.panel { padding: 22px 24px; border-radius: 30px; }
.panel-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 14px; }
.panel-head h2 { margin: 0; font-size: 20px; font-weight: 600; }
.quick-list { list-style: none; margin: 0; padding: 0; }
.quick-list li { display: flex; flex-direction: column; gap: 4px; padding: 12px 0; border-bottom: 1px solid var(--c-line-soft); }
.quick-list li:last-child { border-bottom: 0; }
.quick-title { font-size: 14px; color: var(--c-ink); font-weight: 500; }
.quick-meta { font-size: 12px; color: var(--c-muted); }
@media (max-width: 960px) {
  .page-heading { flex-direction: column; }
  .page-heading h1 { font-size: 32px; }
  .hero-grid { grid-template-columns: repeat(2, 1fr); }
  .columns { grid-template-columns: 1fr; }
}
</style>
