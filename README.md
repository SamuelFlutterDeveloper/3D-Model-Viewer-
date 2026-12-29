# 3D Model Viewer (Android — Screening Task)

A single-activity Kotlin Android application that loads and displays up to 5+ bundled `.glb` 3D models simultaneously, where each model can be independently moved, resized, rotated, zoomed, labeled, and closed.

---

## 1. 3D Library Choice & Why

**Library:** Google **Filament** (`filament-android` + `gltfio-android` `1.56.0`) with **Android Views** (no Compose, no Fragments).

- **Why Filament over SceneView/Unity/custom GLES:** Filament provides direct, low-level control over `Engine`, `Renderer`, `View`, `Scene`, `Camera`, `SwapChain`, and `ResourceLoader` with full PBR glTF 2.0 support and minimal native overhead.
- **Why not `filament-utils` (`ModelViewer`):** Skipping `ModelViewer` and `filamat` avoids shipping the runtime shader compiler and gives deterministic control over multi-view rendering, gesture isolation, and exact resource destruction.
- **Why Android Views over Compose:** Lower baseline RAM/startup overhead on 2–3 GB devices and direct `SurfaceView` + `MotionEvent` handling with zero recomposition overhead during 60 fps multi-touch gestures.
- **Why OpenGL ES backend:** Explicitly requests `Engine.Backend.OPENGL` for predictable behavior and lower driver overhead across older Android 7–11 GPUs where Vulkan drivers are often incomplete or unstable.

---

## 2. Architecture & Resource Ownership

- **Single Activity (`MainActivity`):** No Fragments or second Activities. The "Add model" picker is an inline overlay sheet.
- **One Shared Engine + One `SurfaceView` (`FilamentEngineHost`):**
  - Instead of creating 5 separate `SurfaceView`s / EGL contexts / Filament engines, **all loaded models share one `Engine`, one `Renderer`, one `UbershaderProvider`, one `AssetLoader`, one `ResourceLoader`, one procedural `IndirectLight`, and two shared solid-color `Skybox` instances** (normal vs interaction tint).
  - Each model owns its own `Scene`, `View`, `Camera`, `FilamentAsset`, and two shadowless directional light entities, rendered into a sub-viewport matching its container rectangle (`View.viewport`).
- **One Custom Overlay View (`ModelCanvasOverlayView`):**
  - Draws all container borders, fake-elevation rims, color-coded headers with part-count subtitles, the 3 always-visible circular buttons (Interaction toggle, Label toggle, Close), mode badge, live zoom readout pill, CAD-style elbowed leader lines, ringed anchor dots, and rounded label pills directly on a single `Canvas`.
  - Eliminates inflating dozens of nested ViewGroups/TextViews and prevents layout/measure thrashing during drags, resizes, rotations, and zooms.
- **Additional Studio UX (Zero Extra Overhead):**
  - **Load all 5** button in the picker sheet loads all five bundled `.glb` models sequentially off the UI thread and tiles them cleanly.
  - **Floating bottom dock** with **Add model**, **Arrange** (responsive auto-grid), and **Clear all** (frees all native resources at once).
  - **Double-tap in Interaction mode** resets a model's 3D orbit orientation and zoom without moving or resizing its container.
  - **Mode-aware quick controls bar** (above the dock): shows **Size `−`/`+` & Expand/Restore** in Normal mode, and **Zoom `−`/`+` & Reset** in Interaction mode (keeps container headers strictly at the 3 required buttons and preserves mode separation).
  - **1-finger corner resize grip** (bottom-right L-bracket) in Normal mode for easy resizing on emulators and one-handed devices.
  - **Import `.glb` model from device** (Storage Access Framework, zero runtime permissions): validates GLB v2 headers, saves to app-private `filesDir/imported_models/`, parses `extras.prop` labels, and supports removing imported models directly from the picker.
  - **Collapsible Performance Monitor** (tap the top-right stats pill) displays active model count, FPS, CPU frame time (`ms`), JVM heap usage (`MB`), and visible/total label counts.
- **Strict Mode Isolation (`ModelCanvasOverlayView` + `OrbitState`):**
  - **Normal mode:** 1-finger drag moves container `(x, y)` only; 2-finger pinch resizes container `(width, height)` only (model viewport and camera distance auto-fit the unit sphere inside the new aspect ratio).
  - **Interaction mode:** 1-finger drag rotates `orbit (yaw, pitch)` only; 2-finger pinch zooms `orbit.zoom` only; container bounds are never touched.
  - Lifting one finger after a pinch locks out single-finger continuation until `ACTION_UP` so containers never jump.
  - Header button presses consume touches independently and never leak into drag/rotate/zoom.
- **GLB Part Labels (`GlbLabelParser`):**
  - Parses the GLB v2 binary header and JSON chunk off the UI thread (`Dispatchers.IO`).
  - Extracts only nodes carrying a non-empty `extras.prop` string and binds them to their Filament entity handles.
  - Every rendered frame, after `TransformManager.commitLocalTransformTransaction()`, reads each node's **actual world transform** (`getWorldTransform`, indices 12–14 — critical for `solarsystem.glb` whose label nodes are children of scaled/translated planet nodes) and projects it through the active `Camera` matrices into screen pixels.
  - Labels start **hidden** when a model is first loaded.
- **Clean Destruction on Close (`ModelInstance.destroy`):**
  - Detaches shared `Skybox`/`IndirectLight`, removes asset and light entities from the scene, calls `assetLoader.destroyAsset(asset)`, destroys lights, `View`, `Scene`, `Camera` component, and destroys entities in `EntityManager`.

---

## 3. Key Performance Optimizations

1. **Single EGL context & single `SurfaceView`:** Eliminates 5× context overhead, shader recompilation, and `TextureView` composition copies.
2. **Immediate CPU memory eviction:** `noCompress += listOf("glb")` + `openFd()` direct-buffer load avoids double-buffering; `resourceLoader.evictResourceData()` and `asset.releaseSourceData()` run right after GPU upload to free duplicate CPU buffers (~16 MB across all 5 assets).
3. **Aggressive GPU cost reduction:** Shadows disabled, MSAA/FXAA disabled, dithering disabled, AO/bloom/fog/DoF/vignette/SSR/dynamic resolution disabled, `ColorGrading.QualityLevel.LOW`, `hdrColorBuffer = LOW`, and opaque card `Skybox` (`BlendMode.OPAQUE`) to avoid alpha-blending readbacks on overlapping containers.
4. **Procedural spherical-harmonics IBL:** Crisp PBR lighting with **0 KB** disk/texture memory.
5. **On-demand (dirty-flag) `Choreographer` rendering:** Renders only when state changes (drag, resize, rotate, zoom, toggle, load/close), saving battery and preventing thermal throttling when idle.
6. **Zero-allocation frame & draw loops:** Pre-allocated `FloatArray`/`DoubleArray` matrices, `Paint`, `RectF`, `FontMetrics`, and sort index buffers prevent GC pauses during gestures.
7. **Asynchronous GLB loading:** File I/O and JSON label parsing run on `Dispatchers.IO`; only Filament GPU upload runs on the main thread.
8. **R8 minification + resource shrinking:** Enabled for release builds with explicit Filament JNI keep rules (`app/proguard-rules.pro`).

---

## 4. Trade-offs Made

- **OpenGL ES over Vulkan:** Trades marginal peak throughput on flagship phones for far better compatibility and stability on low-end/older GPUs.
- **Disabled shadows, AA, and bloom:** Slight visual softening vs major fill-rate, memory, and frame-time wins on Mali/Adreno low-end GPUs.
- **Static pose for `Fiagena.glb`:** The bundled file includes 10 animations; keeping them static avoids continuous CPU/GPU animation updates when idle and reduces frame work with 5 models loaded.
- **Opaque card skyboxes:** Prevents visual clutter when overlapping containers cover each other and skips blending overhead, instead of translucent glass cards.
- **No runtime texture downsampling yet:** Original `.glb` assets are kept unmodified in `app/src/main/assets/models/`.

---

## 5. Profiling & What to Inspect

To profile on a 2–3 GB RAM device with 5 models loaded:
- **Android Studio Profiler (Memory & CPU):** Confirm memory returns toward baseline when models are closed; confirm near-zero allocations during continuous drag/rotate/zoom.
- **Perfetto / System Trace:** Inspect `Choreographer#doFrame` and render-thread GPU work while dragging/rotating with 5 models visible.
- **Live Performance Monitor:** Tap the top-right stats pill to inspect active models, FPS, CPU frame time (`ms`), JVM heap (`MB`), and visible labels.

---

## 6. Known Limitations & Asset Notes

- **Bundled asset note (`solarsystem.glb`):** Contains one node (`Empty.004`) whose original `extras.prop` value is `"Bronchial tree"`. The app faithfully renders `extras.prop` verbatim as specified.
- **`solarsystem.glb` texture footprint:** Embeds one `4096×2048` and four `2048×1024` JPEG textures (~90 MB decoded with mipmaps on GPU). On very tight 2 GB devices, loading `solarsystem.glb` alongside all other models is the largest RAM contributor.
- **100 ms–500 ms synchronous GPU upload:** `ResourceLoader.loadResources()` uploads textures on the main thread when a large model first loads; `asyncBeginLoad()` would smooth this further.
- **No multi-frame animation or inertia/fling:** Models stop immediately when touch lifts; intentional for crisp control and idle power savings.

---

## 7. What I Would Improve With More Time

- Switch to `ResourceLoader.asyncBeginLoad()` + `asyncUpdateLoad()` for non-blocking progressive GPU uploads.
- Downsample textures >1024 px dynamically on low-RAM devices (`ActivityManager.isLowRamDevice`).
- Use `assetLoader.createInstancedAsset()` when duplicate copies of the same `.glb` are added to share GPU buffers.
- Add an optional animation play/pause toggle for animated models like `Fiagena.glb`.
- Add spring-based label placement to minimize crossing connector lines in dense views like `Microscope.glb` (12 labels).

---

## 8. Devices Tested On

- **JVM unit tests:** Executed locally (see `ModelViewerUnitTest.kt` — covers GLB label parsing on all 5 real `.glb` files, `OrbitState`, `MathUtils` centering/projection).
- **Physical Android device(s):** _Not yet connected in this build environment — update this line with device model, Android version, RAM, and observed FPS/RAM from Profiler before final submission._

---

## 9. Building & Signing

- **Debug APK:** `./gradlew assembleDebug`
- **Release APK:** `./gradlew assembleRelease` (minify + shrink enabled)
- **Unit Tests:** `./gradlew testDebugUnitTest`
- **Signing:** Sign the release APK in Android Studio (**Build → Generate Signed App Bundle / APK**) or configure a release `signingConfig` with your keystore (never commit your keystore to GitHub).
