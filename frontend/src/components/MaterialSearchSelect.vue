<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue';
import { request } from '../api';

type Material = { materialCode: string; materialName: string; specification: string };
const props = defineProps<{
  id: string;
  modelValue: string;
  ariaLabel?: string;
  placeholder?: string;
  required?: boolean;
  disabled?: boolean;
}>();
const emit = defineEmits<{
  'update:modelValue': [value: string];
  input: [];
  select: [material: Material];
  blur: [];
}>();

const query = ref('');
const results = ref<Material[]>([]);
const expanded = ref(false);
const loading = ref(false);
const error = ref('');
const activeIndex = ref(-1);
let timer = 0;
let requestId = 0;

function search(term: string) {
  window.clearTimeout(timer);
  const currentRequest = ++requestId;
  loading.value = true;
  error.value = '';
  timer = window.setTimeout(async () => {
    try {
      const materials = await request<Material[]>(`/materials/suggestions?q=${encodeURIComponent(term)}`);
      if (currentRequest !== requestId) return;
      results.value = materials;
      activeIndex.value = materials.length ? 0 : -1;
    } catch (e: any) {
      if (currentRequest !== requestId) return;
      error.value = e.message || '物料搜索失败';
      results.value = [];
      activeIndex.value = -1;
    } finally {
      if (currentRequest === requestId) loading.value = false;
    }
  }, 120);
}

function openList() {
  if (props.disabled) return;
  query.value = props.modelValue || '';
  expanded.value = true;
  search(query.value);
}

function updateQuery(event: Event) {
  query.value = (event.target as HTMLInputElement).value;
  emit('update:modelValue', query.value);
  emit('input');
  expanded.value = true;
  search(query.value);
}

function choose(material: Material) {
  query.value = material.materialCode;
  emit('update:modelValue', material.materialCode);
  emit('select', material);
  expanded.value = false;
}

function closeOnFocusout(event: FocusEvent) {
  const container = event.currentTarget as HTMLElement;
  if (!container.contains(event.relatedTarget as Node | null)) {
    expanded.value = false;
    emit('blur');
  }
}

function keydown(event: KeyboardEvent) {
  if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
    event.preventDefault();
    if (!expanded.value) {
      openList();
      return;
    }
    if (results.value.length) {
      const direction = event.key === 'ArrowDown' ? 1 : -1;
      activeIndex.value = (activeIndex.value + direction + results.value.length) % results.value.length;
    }
  } else if (event.key === 'Enter' && expanded.value) {
    const material = results.value[activeIndex.value];
    if (material) {
      event.preventDefault();
      choose(material);
    }
  } else if (event.key === 'Escape' && expanded.value) {
    event.preventDefault();
    event.stopPropagation();
    expanded.value = false;
  }
}

onBeforeUnmount(() => {
  window.clearTimeout(timer);
  requestId++;
});
</script>

<template>
  <div class="material-search" @focusout="closeOnFocusout">
    <input :id="id" type="text" role="combobox" autocomplete="off" :aria-label="ariaLabel" :value="expanded ? query : modelValue"
      :placeholder="placeholder || '输入物料编码、名称或规格型号搜索'" :required="required" :disabled="disabled" :maxlength="80"
      :aria-expanded="expanded" aria-autocomplete="list" :aria-controls="`${id}-options`"
      @focus="openList" @input="updateQuery" @keydown="keydown">
    <div v-if="expanded" class="material-dropdown">
      <div :id="`${id}-options`" role="listbox" aria-label="有效物料">
        <button v-for="(material, index) in results" :id="`${id}-option-${index}`" :key="material.materialCode"
          type="button" role="option" :aria-selected="index === activeIndex"
          :class="{ active: index === activeIndex }" @pointerdown.prevent @click="choose(material)">
          <strong>{{ material.materialCode }}</strong>
          <span>{{ material.materialName }}<small>{{ material.specification || '无规格型号' }}</small></span>
        </button>
      </div>
      <p v-if="loading" class="material-status" role="status">正在搜索物料…</p>
      <p v-else-if="error" class="material-status error" role="status">{{ error }}</p>
      <p v-else-if="!results.length" class="material-status" role="status">没有匹配的有效物料</p>
    </div>
  </div>
</template>

<style scoped>
.material-search { position: relative; flex: 1; min-width: 0; }
.material-dropdown { position: absolute; top: calc(100% + 5px); left: 0; right: 0; z-index: 20; padding: 4px 0; border: 1px solid #ced8e4; border-radius: 7px; background: #fff; box-shadow: 0 6px 18px #2332481a; }
[role="listbox"] { max-height: 240px; overflow-y: auto; }
[role="option"] { display: flex; flex-direction: column; align-items: flex-start; gap: 2px; width: 100%; padding: 8px 12px; border: 0; border-radius: 0; text-align: left; }
[role="option"].active { background: #edf6f6; }
[role="option"] span { color: #53647a; font-size: 13px; }
[role="option"] small { display: block; color: #8794a5; }
.material-status { margin: 0; padding: 12px; color: #718197; font-size: 13px; }
.material-status.error { margin: 6px; padding: 8px; }
</style>
