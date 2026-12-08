# Refocus — Computational DSLR Optics & AI Photo Restore

**SAROTECH** | By **Prashant Latta**

Refocus is a 100% offline, ad-free Android computational photography editor featuring:
- **Linear-Light OpenGL ES 3.0 DSLR Bokeh** (`f/1.4` to `f/16` mechanical haptic dial, 4 optical lens profiles, highlight bloom, 6/8-blade aperture shapes, Cat's Eye, Foreground Blur)
- **Depth Engine + Guided Edge Filter** (supports drop-in `Depth Anything V2 Small INT8` ONNX model + zero-crash built-in fallback)
- **Depth Brush** (manual focus/blur edge touch-up)
- **Intelligent Zone Grading** (independent Subject vs Background exposure, contrast, warmth, saturation)
- **Film & Optics** (35mm organic grain, vignette, soft warm halation, subject clarity)
- **AI Photo Enhancer** (Natural Restore, HD 2x Upscale, Clarity Boost with tiled ONNX support + skin-safe natural texture blend)

## Quick APK Build (GitHub Actions)
1. Upload/push this repository to GitHub (`main` branch).
2. Open the **Actions** tab -> **Build Refocus APK**.
3. Download `Refocus-SAROTECH-v1.0.0` from Artifacts and install on Android (API 26+).

## Optional Neural ONNX Models
The app works out-of-the-box without external models. For neural depth & super-resolution, place quantized `.onnx` files into `app/src/main/assets/models/`:
- `depth_anything_v2_small_int8.onnx`
- `realesrgan_x2_natural_int8.onnx`
