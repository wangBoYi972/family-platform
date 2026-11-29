<script setup>
// 共享今天聚合页：待办、逾期、纪念日倒计时与家庭数据。鉴权请求由宿主通过别名注入。
import { computed, onMounted, onBeforeUnmount, ref, h } from "vue";
import { request } from "@app/utils/request";
import { localDate } from "../tasks.mjs";

const emit = defineEmits(["session-ended", "go"]);
const today = ref(localDate());
const tasks = ref([]), events = ref([]), dynamics = ref([]), members = ref([]);
const loading = ref(false), error = ref("");

/** 内联数字滚动组件，避免为共享面板再引入一个只在单端存在的 CountTo.vue。 */
const CountTo = {
  props: { value: { type: Number, default: 0 }, suffix: { type: String, default: "" } },
  setup(props) {
    const shown = ref(0);
    let frame = 0;
    function run(to) {
      if (typeof requestAnimationFrame !== "function") { shown.value = to; return; }
      cancelAnimationFrame(frame);
      const from = shown.value;
      const start = performance.now();
      const step = now => {
        const progress = Math.min((now - start) / 900, 1);
        const eased = 1 - Math.pow(1 - progress, 3);
        shown.value = Math.round(from + (to - from) * eased);
        if (progress < 1) frame = requestAnimationFrame(step);
      };
      frame = requestAnimationFrame(step);
    }
    onMounted(() => run(props.value));
    onBeforeUnmount(() => cancelAnimationFrame(frame));
    return () => h("text", { class: "mf-num" }, `${shown.value}${props.suffix}`);
  }
};

const todayTasks = computed(() => tasks.value.filter(item => item.status !== "COMPLETED" && item.deadline && item.deadline <= today.value));
const overdue = computed(() => tasks.value.filter(item => item.status !== "COMPLETED" && item.deadline && item.deadline < today.value));
const doneRate = computed(() => {
  if (!tasks.value.length) return 0;
  return Math.round((tasks.value.filter(item => item.status === "COMPLETED").length / tasks.value.length) * 100);
});
const monthEvents = computed(() => {
  const prefix = today.value.slice(0, 7);
  return events.value.filter(item => item.eventDate?.startsWith(prefix) || item.yearly);
});

function nextOccurrence(row) {
  if (!row.eventDate) return null;
  const [year, month, day] = row.eventDate.split("-").map(Number);
  const base = new Date(today.value + "T00:00:00");
  const target = new Date(row.yearly ? base.getFullYear() : year, month - 1, day);
  if (row.yearly && target < base) target.setFullYear(base.getFullYear() + 1);
  const days = Math.round((target - base) / 86400000);
  if (days < 0) return null;
  return { days, title: row.title };
}
const countdowns = computed(() => events.value
  .map(nextOccurrence).filter(Boolean).sort((a, b) => a.days - b.days).slice(0, 2));
const weekday = computed(() => ["星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"][new Date(today.value + "T00:00:00").getDay()]);
const dateCaption = computed(() => {
  const [, month, day] = today.value.split("-");
  return `${Number(month)} 月 ${Number(day)} 日`;
});
const metricItems = computed(() => [
  { key: "tasks", label: "任务完成率", value: doneRate.value, suffix: "%" },
  { key: "calendar", label: "本月安排", value: monthEvents.value.length, suffix: "" },
  { key: "members", label: "家庭成员", value: members.value.length, suffix: "" },
  { key: "dynamics", label: "最近动态", value: dynamics.value.length, suffix: "" }
]);

async function load() {
  today.value = localDate();
  loading.value = true;
  error.value = "";
  try {
    const [taskList, calendar, feed, people] = await Promise.all([
      request("/tasks"), request("/calendar"), request("/dynamics"), request("/users/members")
    ]);
    tasks.value = taskList;
    events.value = calendar;
    dynamics.value = feed;
    members.value = people;
  } catch (e) {
    error.value = e.message || "今天的内容加载失败";
    if (e.status === 401) emit("session-ended");
  } finally { loading.value = false; }
}
function go(target) { emit("go", target); }

onMounted(load);
defineExpose({ load, sync: load });
</script>

<template>
  <view class="overview">
    <view class="today-card mf-card mf-rise" style="--i:0">
      <view class="today-info">
        <text class="today-note">{{ todayTasks.length ? `今天有 ${todayTasks.length} 件事要处理` : "今天没有到期待办，安心陪家人" }}</text>
        <text class="today-sub">{{ weekday }} · {{ dateCaption }}<text v-if="overdue.length" class="warn"> · 已逾期 {{ overdue.length }} 件</text></text>
      </view>
      <view v-if="countdowns.length" class="countdown-list">
        <view v-for="(item, index) in countdowns" :key="item.title" class="countdown mf-press" :style="{ '--i': index }" @click="go({ key: 'calendar' })">
          <text class="days">{{ item.days === 0 ? "今天" : item.days + " 天" }}</text>
          <text class="countdown-title">{{ item.title }}</text>
        </view>
      </view>
    </view>

    <view class="metrics">
      <view v-for="(item, index) in metricItems" :key="item.key" class="metric mf-card mf-card--flat mf-lift mf-press mf-rise" :style="{ '--i': index + 1 }" @click="go({ key: item.key })">
        <CountTo class="figure" :value="item.value" :suffix="item.suffix" />
        <text class="caption">{{ item.label }}</text>
      </view>
    </view>

    <view v-if="loading" class="metrics">
      <view v-for="index in 4" :key="index" class="metric mf-card mf-card--flat"><view class="mf-skeleton sk-block small"></view></view>
    </view>
    <view v-else-if="error" class="state mf-card mf-card--flat"><text>{{ error }}</text><button class="retry" @click="load">重新加载</button></view>
  </view>
</template>

<style scoped>
.overview{display:flex;flex-direction:column;gap:16px}
.today-card{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:12px 18px;padding:16px 22px;border-radius:30px;background:rgba(255,255,255,.54);border:1px solid rgba(255,255,255,.8);backdrop-filter:blur(20px)}
.today-info{min-width:0}
.today-note{display:block;font-size:18px;font-weight:500;color:var(--c-ink);font-family:var(--font-display)}
.today-sub{display:block;font-size:11px;color:var(--c-muted);margin-top:4px}
.warn{color:var(--c-danger)}
.countdown-list{display:flex;gap:10px;flex-wrap:wrap}
.countdown{display:flex;align-items:center;gap:9px;padding:7px 12px 7px 7px;margin:0 -4px;border-radius:var(--r-pill);cursor:pointer;transition:transform var(--t-fast) var(--e-spring)}
.countdown:active{transform:scale(.95)}
.days{background:#4F7DC6;color:#F4F7FF;border-radius:30px;padding:4px 10px;font-size:11px;font-weight:650;flex-shrink:0}
.countdown-title{font-size:12px;font-weight:560;color:var(--c-ink);max-width:130px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.metrics{display:grid;grid-template-columns:repeat(4,1fr);gap:12px}
.metric{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:5px;padding:16px 8px;text-align:center;border-radius:30px;cursor:pointer;background:rgba(255,255,255,.54);border:1px solid rgba(255,255,255,.8)}
.metric .figure{font-family:var(--font-display);font-size:32px;font-weight:500}
.state{text-align:center;color:var(--c-muted);font-size:13px;padding:26px 12px;border-radius:var(--r-lg)}
.state button{margin-top:10px;font-size:12px}
.retry{border-radius:var(--r-pill);background:var(--c-primary-soft);color:var(--c-primary-deep);border:0;padding:8px 20px}
.sk-block{height:52px}
.sk-block.small{height:44px}
@media(max-width:760px){
  .today-card{padding:15px 18px}
  .metrics{gap:8px}
  .metric{padding:12px 4px}
  .metric .figure{font-size:24px}
  .caption{font-size:10px}
}
</style>
