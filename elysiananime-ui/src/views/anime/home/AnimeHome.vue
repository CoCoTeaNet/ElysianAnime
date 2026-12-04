<template>
  <div class="ea-home">
    <header class="ea-home__header">
      <h1 class="ea-home__greeting">{{ greeting }}，{{ nickname }}</h1>
      <AnimeFilterBar :keyword="keyword" :active-count="activeFilterCount"
                      @search="onSearch" @open-filter="filterVisible = true"
                      @quick-subscribe="quickSubscribeVisible = true"
                      @add="addDialogVisible = true"/>
    </header>

    <div class="ea-home__top">
      <ContinueWatching ref="continueWatchingRef" class="ea-home__continue" @play="onContinuePlay"/>
      <RecentUpdateStrip class="ea-home__updates" @open="onOpenOpus" @more="router.push({name: 'Dashboard'})"/>
    </div>

    <section class="ea-home__list">
      <div class="ea-home__list-head">
        <h2 class="ea-home__section-title">媒体库</h2>
        <div class="ea-home__tabs">
          <button
              v-for="tab in tabs"
              :key="tab.key"
              class="ea-home__tab"
              :class="{'is-active': activeTab === tab.key}"
              @click="onTabChange(tab.key)"
          >
            {{ tab.label }}
          </button>
        </div>
      </div>

      <div v-if="!loading && records.length && filters.hasResource === 1" class="ea-home__tip">
        <span>只看有资源：暂无资源的番剧（刚添加或还没扫描到资源）已隐藏</span>
        <el-button link type="primary" @click="onShowAllResources">显示全部</el-button>
      </div>

      <div v-loading="loading" class="ea-home__grid-wrap">
        <div v-if="records.length" class="ea-home__grid">
          <AnimeCard
              v-for="item in records"
              :key="String(item.id)"
              :opus="item"
              @open="onOpenOpus"
              @play="onPlayOpus"
              @follow="onFollow"
              @unfollow="onUnfollow"
              @mark-finished="onMarkFinished"
              @feed="onFeed"
          />
        </div>
        <div v-else-if="!loading" class="ea-home__empty">
          <p class="ea-home__empty-title">{{ emptyTitle }}</p>
          <p v-if="emptyHint" class="ea-home__empty-hint">{{ emptyHint }}</p>
          <div v-if="filters.hasResource === 1 || hasActiveFilter" class="ea-home__empty-actions">
            <el-button v-if="filters.hasResource === 1" @click="onShowAllResources">显示全部番剧</el-button>
            <el-button v-if="hasActiveFilter" text @click="onClearFilters">清除筛选条件</el-button>
          </div>
        </div>
      </div>

      <div class="ea-home__pager">
        <el-pagination
            background
            layout="total, prev, pager, next"
            :total="total"
            :page-size="pageSize"
            :current-page="pageNo"
            @current-change="onPageChange"
        />
      </div>
    </section>

    <FilterDrawer v-model="filterVisible" :filters="filters" :status-locked="statusLocked" @apply="onFilterApply"/>
    <AddOpusDialog v-model="addDialogVisible" @success="loadList"/>
    <QuickSubscribeDialog v-model="quickSubscribeVisible" @success="loadList"/>
    <FeedDialog v-model="feedVisible" :opus="feedTarget"/>
  </div>
</template>

<script lang="ts" setup>
defineOptions({name: "AnimeHome"});
import {computed, onMounted, reactive, ref, watch} from "vue";
import {useRoute, useRouter} from "vue-router";
import {ElMessage} from "element-plus";
import {listByUser} from "@/api/anime/ani-opus-api";
import userOpusApi from "@/api/anime/ani-user-opus-api";
import {reqCommonFeedback} from "@/api/ApiFeedback";
import {useStore} from "@/store";
import AnimeFilterBar from "./components/AnimeFilterBar.vue";
import ContinueWatching from "./components/ContinueWatching.vue";
import RecentUpdateStrip from "./components/RecentUpdateStrip.vue";
import AnimeCard from "./components/AnimeCard.vue";
import FilterDrawer, {HomeFilters} from "./components/FilterDrawer.vue";
import AddOpusDialog from "./components/AddOpusDialog.vue";
import QuickSubscribeDialog from "@/components/anime/QuickSubscribeDialog.vue";
import FeedDialog from "./components/FeedDialog.vue";

const route = useRoute();
const router = useRouter();
const store = useStore();

const tabs = [
  {key: 'all', label: '全部番剧', status: [] as string[], isFollow: undefined},
  {key: 'follow', label: '我的追番', status: [] as string[], isFollow: 1},
  // 后端 read_status 是 TINYINT（0 未看 / 1 已看 / 2 在看），必须传码值，传中文会被 MySQL 隐式转成 0
  {key: 'reading', label: '在看', status: ['2'], isFollow: 1},
  {key: 'unread', label: '未看', status: ['0'], isFollow: 1},
  {key: 'finished', label: '已看完', status: ['1'], isFollow: 1},
];

const activeTab = ref('all');
const keyword = ref('');
const filterVisible = ref(false);
const addDialogVisible = ref(false);
const quickSubscribeVisible = ref(false);
const feedVisible = ref(false);
const feedTarget = ref<any>(null);
const continueWatchingRef = ref<any>(null);

// 默认只看有资源的番剧
const filters = reactive<HomeFilters>({status: [], months: [], years: [], hasResource: 1});

const records = ref<any[]>([]);
const total = ref(0);
const pageNo = ref(1);
const pageSize = 40;
const loading = ref(false);

const emptyTitle = computed(() => {
  if (keyword.value || activeFilterCount.value > 0) return '没有符合条件的番剧';
  if (activeTab.value !== 'all') return '这个页签下还没有番剧';
  return '媒体库里还没有番剧，先添加一部吧';
});

const emptyHint = computed(() => filters.hasResource === 1
    ? '「只看有资源」已开启，刚添加或还没扫描到资源的番剧不会显示'
    : '');

// 页签自带进度限定时，抽屉里的进度勾选不生效
const statusLocked = computed(() => {
  const tab = tabs.find(t => t.key === activeTab.value);
  return !!tab && tab.status.length > 0;
});

const activeFilterCount = computed(() => {
  const statusCount = statusLocked.value ? 0 : filters.status.length;
  const resourceCount = filters.hasResource === 1 ? 0 : 1;
  return statusCount + filters.months.length + filters.years.length + resourceCount;
});

const hasActiveFilter = computed(() => !!keyword.value || activeFilterCount.value > 0);

const nickname = computed(() => store.state.userInfo.nickname || '番剧迷');
const greeting = computed(() => {
  const h = new Date().getHours();
  if (h < 6) return '夜深了';
  if (h < 12) return '早上好';
  if (h < 18) return '下午好';
  return '晚上好';
});

onMounted(() => {
  syncFromQuery();
  loadList();
});

watch(() => route.query, () => {
  syncFromQuery();
  loadList();
});

const syncFromQuery = () => {
  const q = route.query;
  keyword.value = (q.searchKey as string) || '';
  activeTab.value = (q.tab as string) || 'all';
  filters.status = q.status ? String(q.status).split(',') : [];
  filters.months = q.months ? String(q.months).split(',') : [];
  filters.years = q.years ? String(q.years).split(',') : [];
  // 默认只看有资源；关闭时显式写 hasResource=0，避免回退到默认值
  filters.hasResource = String(q.hasResource) === '0' ? -1 : 1;
  pageNo.value = Number(q.pageNo) || 1;
};

const applyQuery = () => {
  const tab = tabs.find(t => t.key === activeTab.value);
  const query: Record<string, any> = {};
  if (keyword.value) query.searchKey = keyword.value;
  if (activeTab.value !== 'all') query.tab = activeTab.value;
  if (filters.status.length && !tab?.status.length) query.status = filters.status.join(',');
  if (filters.months.length) query.months = filters.months.join(',');
  if (filters.years.length) query.years = filters.years.join(',');
  // 开关默认开启，仅在关闭时写 0 以便刷新后仍然关闭
  if (filters.hasResource !== 1) query.hasResource = '0';
  if (pageNo.value > 1) query.pageNo = String(pageNo.value);
  router.push({query});
};

// 请求序号：快速切页签时后发的请求可能先返回，旧结果必须丢弃
let reqSeq = 0;

const loadList = () => {
  const seq = ++reqSeq;
  loading.value = true;
  const tab = tabs.find(t => t.key === activeTab.value);
  const status = tab?.status.length ? tab.status : filters.status;
  const param: any = {
    pageNo: pageNo.value,
    pageSize,
    status,
    months: filters.months,
    years: filters.years,
    searchKey: keyword.value,
  };
  if (tab?.isFollow === 1) {
    param.isFollow = 1;
  }
  if (filters.hasResource === 1) {
    param.hasResource = 1;
  }
  const req = listByUser(param);
  reqCommonFeedback(req, (data: any) => {
    if (seq !== reqSeq) {
      return;
    }
    records.value = data.records || [];
    total.value = data.total || 0;
  });
  // reqCommonFeedback 只处理成功分支，失败时 loading 会一直转圈，这里兜住
  req.catch(() => {
    if (seq === reqSeq) {
      ElMessage.error('番剧列表加载失败，请稍后重试');
    }
  }).finally(() => {
    if (seq === reqSeq) {
      loading.value = false;
    }
  });
};

const onSearch = (kw: string) => {
  keyword.value = kw;
  pageNo.value = 1;
  applyQuery();
};

const onTabChange = (key: string) => {
  if (key === activeTab.value) return;
  activeTab.value = key;
  // 页签已限定进度时清掉抽屉里的进度勾选，否则切回「全部番剧」会莫名其妙被筛掉
  if (tabs.find(t => t.key === key)?.status.length) {
    filters.status = [];
  }
  pageNo.value = 1;
  applyQuery();
};

const onFilterApply = (applied: HomeFilters) => {
  Object.assign(filters, applied);
  pageNo.value = 1;
  applyQuery();
};

const onShowAllResources = () => {
  filters.hasResource = -1;
  pageNo.value = 1;
  applyQuery();
};

const onClearFilters = () => {
  keyword.value = '';
  Object.assign(filters, {status: [], months: [], years: [], hasResource: 1});
  pageNo.value = 1;
  applyQuery();
};

const onPageChange = (page: number) => {
  pageNo.value = page;
  applyQuery();
};

const onOpenOpus = (item: any) => {
  router.push({name: 'AnimeDetail', params: {id: item.opusId || item.id}});
};

const onContinuePlay = (item: any) => {
  const query: Record<string, any> = {};
  if (item.mediaId && Number(item.mediaId) > 0) {
    query.ep = String(item.mediaId);
  } else if (item.episodeKey) {
    query.ek = item.episodeKey;
  }
  router.push({name: 'AnimeDetail', params: {id: item.opusId}, query});
};

const onPlayOpus = (opus: any) => {
  const query: Record<string, any> = {};
  if (opus.lastMediaId && Number(opus.lastMediaId) > 0) {
    query.ep = String(opus.lastMediaId);
  } else if (opus.lastEpisodeKey) {
    query.ek = opus.lastEpisodeKey;
  }
  router.push({name: 'AnimeDetail', params: {id: opus.id}, query});
};

const onFollow = (opus: any) => {
  reqCommonFeedback(userOpusApi.follow(opus.id), () => {
    ElMessage.success('已追番');
    loadList();
  });
};

const onUnfollow = (opus: any) => {
  reqCommonFeedback(userOpusApi.unfollow({opusId: opus.id}), () => {
    ElMessage.success('已取消追番');
    // 取消的是当前页最后一条时回退一页，否则列表会停在一个空白页上
    if (records.value.length === 1 && pageNo.value > 1) {
      pageNo.value -= 1;
      applyQuery();
      return;
    }
    loadList();
  });
};

/**
 * 卡片快捷标记已看完：走和详情页同一个接口，后端会清零累计观看时长并同步最近一集，
 * 所以标记后不会又冒到「继续观看」里。
 */
const onMarkFinished = (opus: any) => {
  const req = userOpusApi.update({opusId: opus.id, readStatus: 1});
  reqCommonFeedback(req, () => {
    ElMessage.success('已标记为看完');
    // 已看完且追平最新一集的作品会从「继续观看」里排除，这里主动刷新一次
    continueWatchingRef.value?.reload();
    // 当前列表带观看状态筛选时，这条已不满足条件，必须重新拉取；
    // 其余页签只改本地这一条，避免整页 loading 闪烁和翻页位置丢失
    const tab = tabs.find(t => t.key === activeTab.value);
    if ((tab?.status.length ?? 0) > 0 || filters.status.length > 0) {
      loadList();
      return;
    }
    const target = records.value.find((item: any) => String(item.id) === String(opus.id));
    if (target) {
      target.readStatus = 1;
      target.isCompleted = 1;
    }
  });
  req.catch(() => ElMessage.error('标记失败，请稍后重试'));
};

const onFeed = (opus: any) => {
  feedTarget.value = opus;
  feedVisible.value = true;
};
</script>

<style scoped>
.ea-home {
  max-width: 1560px;
  margin: 0 auto;
}

.ea-home__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--ea-space-4);
  margin-bottom: var(--ea-space-5);
  flex-wrap: wrap;
}

.ea-home__greeting {
  margin: 0;
  font-size: 22px;
  color: var(--ea-text-1);
}

.ea-home__top {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(300px, 380px);
  gap: var(--ea-space-5);
  align-items: start;
  margin-bottom: var(--ea-space-6);
}

.ea-home__top > .ea-home__continue {
  min-width: 0;
  margin-bottom: 0;
}

.ea-home__top > .ea-home__updates {
  min-width: 0;
  margin-bottom: 0;
}

.ea-home__top > .ea-home__updates:only-child {
  grid-column: 1 / -1;
}

@media (max-width: 1024px) {
  .ea-home__top {
    grid-template-columns: minmax(0, 1fr);
    gap: var(--ea-space-6);
  }

  .ea-home__top > .ea-home__continue {
    margin-bottom: 0;
  }
}

.ea-home__list-head {
  display: flex;
  align-items: center;
  gap: var(--ea-space-4);
  margin-bottom: var(--ea-space-3);
}

.ea-home__section-title {
  margin: 0;
  font-size: 18px;
  color: var(--ea-text-1);
}

.ea-home__tabs {
  display: flex;
  gap: var(--ea-space-1);
}

.ea-home__tab {
  border: none;
  background: transparent;
  padding: 6px 14px;
  border-radius: var(--ea-radius-sm);
  font-size: 14px;
  color: var(--ea-text-2);
  cursor: pointer;
  transition: background-color var(--ea-duration), color var(--ea-duration);
}

.ea-home__tab:hover {
  color: var(--ea-text-1);
}

.ea-home__tab.is-active {
  background: var(--ea-color-primary);
  color: #fff;
}

.ea-home__grid-wrap {
  min-height: 200px;
}

.ea-home__grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(180px, 1fr));
  gap: var(--ea-space-4);
}

.ea-home__tip {
  display: flex;
  align-items: center;
  gap: var(--ea-space-2);
  margin-bottom: var(--ea-space-3);
  padding: var(--ea-space-2) var(--ea-space-3);
  border-radius: var(--ea-radius-sm);
  background: var(--ea-surface);
  border: 1px solid var(--ea-border);
  font-size: 12px;
  color: var(--ea-text-2);
}

.ea-home__empty {
  padding: var(--ea-space-6) 0;
  text-align: center;
  color: var(--ea-text-3);
}

.ea-home__empty-title {
  margin: 0;
  font-size: 14px;
  color: var(--ea-text-2);
}

.ea-home__empty-hint {
  margin: var(--ea-space-2) 0 0;
  font-size: 12px;
  color: var(--ea-text-3);
}

.ea-home__empty-actions {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--ea-space-2);
  margin-top: var(--ea-space-3);
}

.ea-home__pager {
  display: flex;
  justify-content: center;
  padding: var(--ea-space-5) 0 var(--ea-space-2);
}

@media (max-width: 768px) {
  .ea-home__grid {
    grid-template-columns: repeat(auto-fill, minmax(140px, 1fr));
    gap: var(--ea-space-3);
  }
}
</style>
