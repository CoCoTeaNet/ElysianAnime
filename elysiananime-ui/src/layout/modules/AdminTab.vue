<template>
  <div class="tags-view">
    <!-- 左滚动 -->
    <el-icon :class="['tags-view__arrow', {'is-hidden': !canScrollLeft}]" @click="scrollBy(-180)">
      <ArrowLeft/>
    </el-icon>

    <div ref="trackRef" class="tags-view__track" @wheel.prevent="onWheel" @scroll="updateArrows">
      <div class="tags-view__list">
        <div
            v-for="item in tabs"
            :key="item.id"
            :class="['tag-item', {'is-active': item.isActive, 'is-affix': isAffix(item)}]"
            :title="item.name"
            @click="onClick(item)"
            @contextmenu.prevent="openContextMenu(item, $event)">
          <span class="tag-item__dot"/>
          <span class="tag-item__label">{{ item.name }}</span>
          <el-icon v-if="!isAffix(item)" class="tag-item__close" @click.stop="onClose(item)">
            <Close/>
          </el-icon>
        </div>
      </div>
    </div>

    <!-- 右滚动 -->
    <el-icon :class="['tags-view__arrow', {'is-hidden': !canScrollRight}]" @click="scrollBy(180)">
      <ArrowRight/>
    </el-icon>

    <el-dropdown trigger="click" @command="onCommand">
      <span class="tags-view__more" title="标签操作">
        <el-icon><ArrowDown/></el-icon>
      </span>
      <template #dropdown>
        <el-dropdown-menu>
          <el-dropdown-item command="refresh">刷新当前</el-dropdown-item>
          <el-dropdown-item command="others">关闭其他</el-dropdown-item>
          <el-dropdown-item command="all" divided>关闭全部</el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>

    <!-- 右键菜单 -->
    <ul v-show="context.visible" class="tag-context" :style="{left: context.left + 'px', top: context.top + 'px'}">
      <li @click="onContextCommand('refresh')">刷新</li>
      <li :class="{'is-disabled': !context.item || isAffix(context.item)}" @click="onContextCommand('close')">关闭</li>
      <li @click="onContextCommand('others')">关闭其他</li>
      <li @click="onContextCommand('all')">关闭全部</li>
    </ul>
  </div>
</template>

<script lang="ts" setup>
import {computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch} from "vue";
import {useRoute} from "vue-router";
import {ArrowDown, ArrowLeft, ArrowRight, Close} from "@element-plus/icons-vue";
import {router} from "@/router";
import {
  HOME_TAB_URL,
  addTabItem,
  closeAllTabs,
  closeOtherTabs,
  refreshCurrentView,
  removeTabItem,
  useStore
} from "@/store";

const store = useStore();
const route = useRoute();

const trackRef = ref<HTMLElement>();
const tabs = computed(() => store.state.tabItems);

/** 标签未溢出时不显示左右箭头，留出更多横向空间 */
const canScrollLeft = ref(false);
const canScrollRight = ref(false);

const updateArrows = () => {
  const track = trackRef.value;
  if (!track) return;
  canScrollLeft.value = track.scrollLeft > 4;
  canScrollRight.value = track.scrollLeft + track.clientWidth < track.scrollWidth - 4;
};

const context = reactive<{
  visible: boolean;
  left: number;
  top: number;
  item: TabItem | null;
}>({visible: false, left: 0, top: 0, item: null});

/** 首页标签常驻，不可关闭 */
const isAffix = (item: TabItem | null) => item?.url === HOME_TAB_URL;

/**
 * 路由变化 → 同步标签。
 * 之前只在 AdminTab 挂载和点击菜单时添加，直接输地址 / 刷新 / 详情跳转都不会产生标签。
 */
watch(() => route.path, () => {
  const title = route.meta?.title;
  if (!title) return;
  addTabItem({name: String(title), url: route.path, isActive: true});
  nextTick(scrollActiveIntoView);
}, {immediate: true});

const onClick = (item: TabItem) => {
  if (item.isActive) return;
  router.push({path: item.url || HOME_TAB_URL}).catch(() => undefined);
};

const onClose = (item: TabItem) => {
  if (!item.id) return;
  removeTabItem(item.id);
};

const scrollBy = (offset: number) => {
  trackRef.value?.scrollBy({left: offset, behavior: 'smooth'});
};

/** 竖向滚轮转横向滚动，标签过多时不用去拖滚动条 */
const onWheel = (event: WheelEvent) => {
  const track = trackRef.value;
  if (!track) return;
  track.scrollLeft += event.deltaY || event.deltaX;
};

const scrollActiveIntoView = () => {
  const active = trackRef.value?.querySelector('.tag-item.is-active') as HTMLElement | null;
  active?.scrollIntoView({block: 'nearest', inline: 'nearest'});
  updateArrows();
};

const openContextMenu = (item: TabItem, event: MouseEvent) => {
  const host = (event.currentTarget as HTMLElement).closest('.tags-view') as HTMLElement | null;
  const rect = host?.getBoundingClientRect();
  context.item = item;
  context.left = event.clientX - (rect?.left || 0);
  context.top = event.clientY - (rect?.top || 0);
  context.visible = true;
};

const hideContextMenu = () => context.visible = false;

const onCommand = (command: string) => {
  const active = tabs.value.find(item => item.isActive) || context.item;
  if (!active) return;
  runCommand(command, active);
};

const onContextCommand = (command: string) => {
  const target = context.item;
  hideContextMenu();
  if (!target) return;
  runCommand(command, target);
};

const runCommand = (command: string, target: TabItem) => {
  switch (command) {
    case 'refresh':
      // 刷新非当前标签时先切过去，否则刷的是别的页面
      if (!target.isActive && target.url) {
        router.push({path: target.url}).then(() => refreshCurrentView()).catch(() => undefined);
      } else {
        refreshCurrentView();
      }
      break;
    case 'close':
      if (isAffix(target)) return;
      if (target.id) removeTabItem(target.id);
      break;
    case 'others':
      if (target.id) closeOtherTabs(target.id);
      break;
    case 'all':
      closeAllTabs();
      break;
  }
};

const onResize = () => scrollActiveIntoView();

onMounted(() => {
  document.addEventListener('click', hideContextMenu);
  window.addEventListener('resize', onResize);
  nextTick(updateArrows);
});

onBeforeUnmount(() => {
  document.removeEventListener('click', hideContextMenu);
  window.removeEventListener('resize', onResize);
});

watch(() => tabs.value.length, () => nextTick(updateArrows));
</script>

<style scoped>
.tags-view {
  position: relative;
  display: flex;
  align-items: center;
  height: 38px;
  padding: 0 8px;
  background: var(--ea-surface, #fff);
  border-bottom: 1px solid var(--ea-border, #EDEFF5);
  flex-shrink: 0;
}

.tags-view__arrow {
  flex-shrink: 0;
  width: 24px;
  height: 24px;
  border-radius: 6px;
  color: var(--el-text-color-secondary);
  cursor: pointer;
  transition: background-color .15s, color .15s, opacity .15s;
}

/* 用 opacity 而不是 display 隐藏：保留占位，否则轨道宽度变化会让滚动位置回弹 */
.tags-view__arrow.is-hidden {
  opacity: 0;
  pointer-events: none;
}

.tags-view__arrow:hover {
  background: var(--el-fill-color-light);
  color: var(--el-color-primary);
}

.tags-view__track {
  flex: 1;
  min-width: 0;
  overflow-x: auto;
  overflow-y: hidden;
  scrollbar-width: none;
  scroll-behavior: smooth;
}

.tags-view__track::-webkit-scrollbar {
  display: none;
}

.tags-view__list {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 38px;
  width: max-content;
  padding: 0 4px;
}

.tag-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 9px;
  border: 1px solid var(--ea-border, #EDEFF5);
  border-radius: 6px;
  background: var(--ea-surface, #fff);
  color: var(--el-text-color-regular);
  font-size: 12px;
  line-height: 1;
  white-space: nowrap;
  cursor: pointer;
  user-select: none;
  transition: color .18s, border-color .18s, background-color .18s;
}

.tag-item:hover {
  color: var(--el-color-primary);
  border-color: var(--el-color-primary-light-5);
}

.tag-item__dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--el-border-color-darker);
  transition: background-color .18s, transform .18s;
}

.tag-item__close {
  width: 14px;
  height: 14px;
  margin-left: 1px;
  border-radius: 50%;
  font-size: 11px;
  transition: background-color .15s, color .15s;
}

.tag-item__close:hover {
  color: #fff;
  background-color: var(--el-color-primary);
}

.tag-item.is-active {
  color: #fff;
  background: var(--el-color-primary);
  border-color: var(--el-color-primary);
  box-shadow: 0 2px 6px rgba(243, 129, 129, .28);
}

.tag-item.is-active .tag-item__dot {
  background: #fff;
}

.tag-item.is-active .tag-item__close:hover {
  background-color: rgba(255, 255, 255, .28);
}

.tags-view__more {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  margin-left: 4px;
  border-radius: 6px;
  color: var(--el-text-color-secondary);
  cursor: pointer;
  transition: background-color .15s, color .15s;
}

.tags-view__more:hover {
  background: var(--el-fill-color-light);
  color: var(--el-color-primary);
}

.tag-context {
  position: absolute;
  z-index: 3000;
  min-width: 120px;
  margin: 0;
  padding: 4px;
  list-style: none;
  background: var(--ea-surface, #fff);
  border: 1px solid var(--ea-border, #EDEFF5);
  border-radius: 8px;
  box-shadow: var(--ea-shadow-2, 0 8px 24px rgba(31, 35, 41, .12));
}

.tag-context li {
  padding: 6px 10px;
  border-radius: 6px;
  font-size: 12px;
  color: var(--el-text-color-regular);
  cursor: pointer;
}

.tag-context li:hover {
  color: var(--el-color-primary);
  background: var(--el-fill-color-light);
}

.tag-context li.is-disabled {
  color: var(--el-text-color-disabled);
  cursor: not-allowed;
  background: transparent;
}
</style>
