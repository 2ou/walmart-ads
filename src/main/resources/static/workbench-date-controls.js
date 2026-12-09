const fieldSelector = 'input[type="date"], input[type="datetime-local"], input[type="month"], input[type="time"], select[data-wb-period]';
const bindings = new Map();

function snapshot(source, field) {
  const describedBy = [
    source.getAttribute("aria-describedby"),
    field.error.hidden ? "" : field.error.id,
  ].filter(Boolean).join(" ");
  const props = {
    id: field.id,
    value: source.value,
    disabled: source.matches(":disabled"),
    required: source.required,
    invalid: source.getAttribute("aria-invalid") === "true",
    ariaLabel: source.getAttribute("aria-label") || undefined,
    ariaLabelledBy: source.getAttribute("aria-labelledby") || undefined,
    ariaDescribedBy: describedBy || undefined,
    onChange: field.onChange,
    onBlur: field.onBlur,
    onOpenChange: field.onOpenChange,
  };
  if (source instanceof HTMLSelectElement) {
    props.options = Array.from(source.options, (option) => ({
      value: option.value,
      label: option.text,
      disabled: option.disabled,
    }));
  } else {
    props.mode = source.type;
    props.min = source.min || undefined;
    props.max = source.max || undefined;
  }
  return props;
}

function syncField(source) {
  if (!source.id || !source.isConnected) return;
  const previous = bindings.get(source);
  if (previous) {
    previous.binding.update(snapshot(source, previous));
    return;
  }
  const mount = window.workbenchReactUI?.mountLegacyDateField;
  if (!mount) return;

  const host = document.createElement("span");
  host.className = "wb-react-root wb-legacy-date-field";
  const error = document.createElement("small");
  error.id = `${source.id}PickerError`;
  error.className = "wb-date-validation";
  error.setAttribute("role", "alert");
  error.hidden = true;
  const id = `${source.id}Picker`;
  source.after(host, error);
  const field = {
    id,
    host,
    error,
    onChange(value) {
      if (!source.isConnected || source.value === value) return;
      source.value = value;
      if (!error.hidden && source.validity.valid) {
        error.hidden = true;
        source.removeAttribute("aria-invalid");
      }
      source.dispatchEvent(new Event("input", { bubbles: true }));
      source.dispatchEvent(new Event("change", { bubbles: true }));
      syncField(source);
    },
    onBlur() {
      source.dispatchEvent(new FocusEvent("blur"));
    },
    onOpenChange(open) {
      host.dataset.pickerOpen = String(open);
    },
  };
  field.binding = mount(host, snapshot(source, field));
  bindings.set(source, field);
  for (const label of Array.from(source.labels || [])) label.htmlFor = id;
  source.classList.add("wb-date-source");
  source.tabIndex = -1;
  source.setAttribute("aria-hidden", "true");
  source.addEventListener("invalid", (event) => {
    event.preventDefault();
    error.textContent = source.validationMessage;
    error.hidden = false;
    source.setAttribute("aria-invalid", "true");
    syncField(source);
    const activeError = source.form?.querySelector(".wb-date-source:invalid") ?? source;
    if (activeError === source) focusWorkbenchDateField(source);
  });
}

export function refreshWorkbenchDateFields(scope) {
  if (!scope) return;
  if (scope instanceof Element && scope.matches(fieldSelector)) syncField(scope);
  scope.querySelectorAll(fieldSelector).forEach(syncField);
}

export function focusWorkbenchDateField(source) {
  const field = bindings.get(source);
  (field?.host.querySelector("input") ?? source)?.focus();
}

/** Keep dynamically re-rendered finance and diagnosis controls connected to the same picker. */
export function initializeWorkbenchDateControls(scope) {
  const refresh = () => refreshWorkbenchDateFields(scope);
  window.addEventListener("workbench-date-controls-ready", refresh, { once: true });
  refresh();
  scope.addEventListener("reset", (event) => queueMicrotask(() => refreshWorkbenchDateFields(event.target)));

  const observer = new MutationObserver((entries) => {
    const changed = new Set();
    for (const entry of entries) {
      if (entry.target instanceof Element && entry.target.matches(fieldSelector)) changed.add(entry.target);
      for (const node of entry.addedNodes) {
        if (!(node instanceof Element)) continue;
        if (node.matches(fieldSelector)) changed.add(node);
        node.querySelectorAll(fieldSelector).forEach((field) => changed.add(field));
      }
    }
    for (const [source, field] of bindings) {
      if (source.isConnected) continue;
      bindings.delete(source);
      field.binding.unmount();
      field.host.remove();
      field.error.remove();
    }
    changed.forEach(syncField);
  });
  observer.observe(scope, {
    subtree: true,
    childList: true,
    attributes: true,
    attributeFilter: ["min", "max", "value", "disabled", "required", "aria-label", "aria-describedby", "aria-labelledby", "aria-invalid"],
  });
}
