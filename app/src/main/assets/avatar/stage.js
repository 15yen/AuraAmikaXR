(() => {
  "use strict";
  const engine = window.OpenAmikaAvatar;
  const canvas = document.getElementById("canvas");
  const area = document.getElementById("stage");
  let status = null;
  const fail = reason => { status = "error " + reason; };
  let phase = null;
  let emotion = null;
  let mouthOpen = 0;
  let mouthForm = 0;
  let allowedEmotions = new Set();
  let app;
  let stopped = false;
  let geometry;
  let framingRetry = null;
  let framing = /*__AURA_INITIAL_FRAMING__*/ null;
  const maxStageWidth = 520;
  const maxStageHeight = 720;

  const bounded = (number, low, high) =>
    Number.isFinite(number) ? Math.min(high, Math.max(low, number)) : 0;

  function applyFrame(frame) {
    if (stopped || !engine?.hasModel) return null;
    const speaking = frame.phase === "surface" || frame.phase === "deep";
    mouthOpen = speaking ? bounded(frame.mouthOpen, 0, 1) : 0;
    mouthForm = speaking ? bounded(frame.mouthForm, -1, 1) : 0;
    const nextEmotion = allowedEmotions.has(frame.emotion) ? frame.emotion : "__idle__";
    if (phase === frame.phase && emotion === nextEmotion) return emotion;
    if (phase !== frame.phase) {
      if (frame.phase === "idle" || frame.phase === "thinking") engine.flush();
      if (phase === "thinking" || frame.phase === "thinking") engine.setBusy(frame.phase === "thinking");
      phase = frame.phase;
    }
    if (emotion !== nextEmotion && nextEmotion !== "__idle__") {
      engine.previewEmotion(nextEmotion);
    }
    emotion = nextEmotion;
    return emotion;
  }

  function measureStage() {
    const width = Math.floor(area.clientWidth);
    const height = Math.floor(area.clientHeight);
    if (!Number.isFinite(width) || !Number.isFinite(height) || width < 1 || height < 1) return null;
    return { width: Math.min(width, maxStageWidth), height: Math.min(height, maxStageHeight) };
  }

  function applyFraming() {
    if (stopped || !app || !geometry || !framing) return null;
    const stage = measureStage();
    if (!stage) return null; // ResizeObserver retries when the WebView has a viewport.
    if (framingRetry !== null) {
      window.cancelAnimationFrame(framingRetry);
      framingRetry = null;
    }
    const { width, height } = stage;
    if (app.screen.width !== width || app.screen.height !== height) {
      app.renderer.resize(width, height);
    }
    const { model, baseWidth, baseHeight } = geometry;
    const scale = Math.min(
      height * framing.heightFactor / baseHeight,
      width * framing.widthFactor / baseWidth,
    );
    const posX = width / 2;
    const posY = height * framing.topFraction + baseHeight * scale / 2;
    model.scale.set(scale, scale);
    model.position.set(posX, posY);
    app.render();
    return { stageW: width, stageH: height, scale, posX, posY };
  }

  function setFraming(value) {
    if (stopped || !value ||
        ![value.topFraction, value.heightFactor, value.widthFactor].every(Number.isFinite)) return null;
    framing = {
      topFraction: bounded(value.topFraction, 0.035, 0.21),
      heightFactor: bounded(value.heightFactor, 0.5, 3.5),
      widthFactor: bounded(value.widthFactor, 0.94, 2.8),
    };
    const applied = applyFraming();
    // A detach and reattach can restore the same size before ResizeObserver notices the zero.
    if (!applied && geometry && framingRetry === null) {
      framingRetry = window.requestAnimationFrame(() => {
        framingRetry = null;
        applyFraming();
      });
    }
    return applied;
  }
  window.AuraStage = Object.freeze({ applyFrame, setFraming, status: () => status });

  canvas.addEventListener("webglcontextlost", () => fail("context-lost"));
  window.addEventListener("pagehide", () => {
    stopped = true;
    if (framingRetry !== null) window.cancelAnimationFrame(framingRetry);
    engine?.setPaused(true);
  }, { once: true });

  async function init() {
    if (!engine || !window.PIXI?.Application) return fail("engine");
    if (!PIXI.utils.isWebGLSupported()) return fail("webgl");
    let registry;
    try {
      const response = await fetch("/api/avatar/models");
      if (!response.ok) return fail("registry");
      registry = await response.json();
    } catch (_) { return fail("registry"); }
    if (stopped) return;
    const modelInfo = registry.models?.find(model => model.role !== "agent");
    if (!modelInfo || !/^[A-Za-z0-9_-]{1,64}$/.test(modelInfo.id)) return fail("no-model");
    allowedEmotions = new Set((registry.emotions || []).filter(key =>
      typeof key === "string" && /^(polite|casual|serious|intimate|whisper)_[a-z_]{1,26}$/.test(key)));

    // Keep renderer coordinates, CSS pixels and backing pixels on the same bounded grid.
    const PixiApplication = PIXI.Application;
    PIXI.Application = class extends PixiApplication {
      constructor(options) {
        const size = measureStage() ?? { width: 1, height: 1 };
        super({ ...options, ...size, resolution: 1, autoDensity: true, antialias: false });
        app = this;
      }
    };
    let result;
    try {
      const load = engine.init({
        area, canvas, fixed: true, modelId: modelInfo.id,
        onProgress: step => { if (step >= 8 && app) app.ticker.maxFPS = 30; },
      });
      // init registers this listener before its first await. Its proportional remapping would
      // otherwise change the transform independently of an absolute framing operation.
      window.removeEventListener("resize", engine.notifyResize);
      result = await load;
    } finally {
      PIXI.Application = PixiApplication;
    }
    if (stopped) return;
    if (!result?.ok) return fail("load");

    const model = engine.internals.model;
    const internal = model.internalModel;
    // Cubism's post-layout intrinsic dimensions are also used by its center-anchor pivot.
    const baseWidth = internal.width;
    const baseHeight = internal.height;
    if (!Number.isFinite(baseWidth) || !Number.isFinite(baseHeight) || baseWidth <= 0 || baseHeight <= 0) {
      return fail("load");
    }
    model.anchor.set(0.5, 0.5);
    geometry = Object.freeze({ model, baseWidth, baseHeight });
    const core = internal.coreModel || internal.model;
    const setParameter = model._lipSyncOriginalSet || core.setParameterValueByIndex.bind(core);
    const openIndex = core.getParameterIndex(modelInfo.mouth_open_param || "ParamMouthOpenY");
    const formIndex = core.getParameterIndex(modelInfo.mouth_form_param || "ParamMouthForm");
    // Cubism fires this after applying motions and expressions, immediately before evaluating the core model.
    internal.on("beforeModelUpdate", () => {
      if (openIndex >= 0) setParameter(openIndex, mouthOpen);
      if (formIndex >= 0) setParameter(formIndex, mouthForm);
    });

    const motionGroups = Object.values(internal.motionManager?.definitions || {});
    const motions = motionGroups.reduce((count, group) => count + (Array.isArray(group) ? group.length : 0), 0);
    applyFraming();
    new ResizeObserver(applyFraming).observe(area);
    status = "ready model=" + modelInfo.id + ", motions=" + motions + ", emotions=" + allowedEmotions.size;
  }
  init().catch(() => fail("load"));
})();
