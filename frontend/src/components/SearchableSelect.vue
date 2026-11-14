<script setup lang="ts">
import { computed, nextTick, ref, watchEffect } from 'vue';

type Option = { value: number; label: string };
const props=defineProps<{
  id: string;
  modelValue?: number;
  options: Option[];
  placeholder?: string;
  required?: boolean;
  disabled?: boolean;
}>();
const emit=defineEmits<{
  'update:modelValue': [value: number];
  change: [value: number];
}>();
const input=ref<HTMLInputElement|null>(null), list=ref<HTMLElement|null>(null);
const expanded=ref(false), query=ref(''), activeIndex=ref(-1);
const selected=computed(()=>props.options.find(option=>option.value===props.modelValue));
const filteredOptions=computed(()=>{
  const words=query.value.trim().toLowerCase().split(/\s+/).filter(Boolean);
  return props.options.filter(option=>words.every(word=>option.label.toLowerCase().includes(word)));
});
const activeOptionId=computed(()=>expanded.value&&filteredOptions.value[activeIndex.value]?`${props.id}-option-${activeIndex.value}`:undefined);
watchEffect(()=>{
  input.value?.setCustomValidity(props.required&&!selected.value?'请从下拉列表中选择一项':'');
});
function openList() {
  if(props.disabled) return;
  query.value='';
  expanded.value=true;
  activeIndex.value=filteredOptions.value.findIndex(option=>option.value===props.modelValue);
  if(activeIndex.value<0&&filteredOptions.value.length) activeIndex.value=0;
  scrollActive();
}
function closeList() { expanded.value=false; }
function toggleList() {
  if(expanded.value) closeList();
  else { input.value?.focus(); openList(); }
}
function search(event: Event) {
  query.value=(event.target as HTMLInputElement).value;
  expanded.value=true;
  activeIndex.value=filteredOptions.value.length?0:-1;
}
function select(option: Option) {
  const changed=option.value!==props.modelValue;
  emit('update:modelValue',option.value);
  closeList();
  if(changed) emit('change',option.value);
}
async function scrollActive() {
  await nextTick();
  list.value?.children.item(activeIndex.value)?.scrollIntoView({block:'nearest'});
}
function keydown(event: KeyboardEvent) {
  if(event.key==='ArrowDown'||event.key==='ArrowUp') {
    event.preventDefault();
    if(!expanded.value) { openList(); return; }
    const count=filteredOptions.value.length;
    if(!count) return;
    activeIndex.value=(activeIndex.value+(event.key==='ArrowDown'?1:-1)+count)%count;
    scrollActive();
  } else if(event.key==='Enter'&&expanded.value) {
    event.preventDefault();
    const option=filteredOptions.value[activeIndex.value];
    if(option) select(option);
  } else if(event.key==='Escape'&&expanded.value) {
    event.preventDefault();
    event.stopPropagation();
    closeList();
  }
}
function focusout(event: FocusEvent) {
  if(!(event.currentTarget as HTMLElement).contains(event.relatedTarget as Node|null)) closeList();
}
</script>

<template>
  <div class="searchable-select" @focusout="focusout">
    <div class="select-input">
      <input :id="id" ref="input" type="text" role="combobox" autocomplete="off"
        :value="expanded?query:(selected?.label||'')" :placeholder="selected?.label||placeholder"
        :required="required&&!selected" :disabled="disabled" :aria-expanded="expanded"
        aria-autocomplete="list" :aria-controls="`${id}-options`" :aria-activedescendant="activeOptionId"
        @focus="openList" @click="!expanded&&openList()" @input="search" @keydown="keydown">
      <button type="button" tabindex="-1" :disabled="disabled" :aria-label="expanded?'收起选项':'展开选项'"
        :aria-expanded="expanded" :aria-controls="`${id}-options`" @pointerdown.prevent @click="toggleList">⌄</button>
    </div>
    <div v-if="expanded" class="select-dropdown">
      <div :id="`${id}-options`" ref="list" role="listbox" aria-label="可选整机">
        <button v-for="(option,index) in filteredOptions" :id="`${id}-option-${index}`" :key="option.value"
          type="button" role="option" tabindex="-1" :aria-selected="option.value===modelValue"
          :class="{active:index===activeIndex,selected:option.value===modelValue}"
          @pointerdown.prevent @click="select(option)">
          <span>{{option.label}}</span><span v-if="option.value===modelValue" aria-hidden="true">✓</span>
        </button>
      </div>
      <p v-if="!filteredOptions.length" class="no-options" role="status">未找到匹配的整机</p>
    </div>
  </div>
</template>

<style scoped>
.searchable-select { position: relative; }
.select-input { position: relative; }
.select-input input { padding-right: 44px; }
.select-input > button { position: absolute; inset: 1px 1px 1px auto; width: 40px; padding: 0; border: 0; background: transparent; font-size: 20px; }
.select-dropdown { position: absolute; top: calc(100% + 5px); left: 0; right: 0; z-index: 5; padding: 4px 0; border: 1px solid #ced8e4; border-radius: 7px; background: #fff; box-shadow: 0 6px 18px #2332481a; }
[role="listbox"] { max-height: 224px; overflow-y: auto; }
[role="option"] { display: flex; justify-content: space-between; align-items: center; gap: 12px; width: 100%; padding: 10px 12px; border: 0; border-radius: 0; text-align: left; overflow-wrap: anywhere; }
[role="option"].active { background: #edf6f6; }
[role="option"].selected { color: #087d81; font-weight: 600; }
.no-options { margin: 0; padding: 16px 12px; color: #718197; font-size: 13px; }
</style>
