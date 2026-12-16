function (file) {
  // this 是当前标签页从快照编号还原的节点。只读控件属性，或取上传入口关联的唯一文件框。
  if (!this.isConnected) return null;
  if (file) {
    const selector = 'input[type=file]:enabled';
    if (this.matches(selector)) return this;
    const linked = this.closest('label')?.control;
    if (linked?.matches(selector)) return linked;
    for (let el = this; el && !el.matches('html,body'); el = el.parentElement) {
      const fields = el.querySelectorAll(selector);
      if (fields.length) return fields.length === 1 ? fields[0] : null;
      if (el.matches('form,main')) break;
    }
    return null;
  }
  const t = this.matches('input,textarea,select') || this.isContentEditable ? this
    : this.closest('label')?.control || this;
  const tag = t.tagName.toLowerCase();
  const fillable = tag === 'textarea' || t.isContentEditable
    || tag === 'input' && ['text','search','tel','url','email','number'].includes(t.type);
  return {tag, type: t.getAttribute('type') || '', role: this.getAttribute('role') || '',
    readonly: !!t.readOnly || t.getAttribute('aria-readonly') === 'true',
    disabled: t.matches(':disabled') || t.getAttribute('aria-disabled') === 'true', nativeSelect: tag === 'select', fillable};
}
