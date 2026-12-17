# Luciferin

**Bring your games, movies, and shows beyond the screen.**

Luciferin fills your walls with the colors on screen, turning every scene into immersive ambient lighting. Capture your PC directly or connect consoles and TV sticks through HDMI capture. Add satellite lights to extend the experience around your room.

[**Firefly Luciferin**](https://github.com/sblantipodi/firefly_luciferin) captures the screen and calculates the colors. [**Glow Worm Luciferin**](https://github.com/sblantipodi/glow_worm_luciferin), the firmware on your LED
controller, brings them to your LEDs. Built together for **ultra-low latency over Wi-Fi, Ethernet, or USB**.

**Why Luciferin?** Luciferin is the naturally occurring light emitting compound responsible for bioluminescence in
fireflies and glow worms. That's the inspiration behind the names Firefly Luciferin and Glow Worm Luciferin.

**Control it from your desktop, phone, or AI assistant.**

<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Quick-start"><img alt="Luciferin logo" align="right" width="100" height="100" src="https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/luciferin_logo.png"></a>

[![Web Installer](https://img.shields.io/website/https/sblantipodi.github.io/glow_worm_luciferin.svg?label=Web%20Installer&down_color=red&down_message=offline&up_color=4bc51d&up_message=online&logo=data%3Aimage%2Fpng%3Bbase64%2CiVBORw0KGgoAAAANSUhEUgAAAIAAAACACAMAAAD04JH5AAAAD1BMVEUAAAD%2F%2F%2F%2F%2F%2F%2F%2F%2FVyL%2F%2F%2F8bK2t7AAAAA3RSTlMAARYXuUDOAAAAhklEQVR42u3WyQ2AMAwEQAz9lxxCCRCuONHse2XPy3JsS98EAAAAAAAAQDpAfLywAgAADAuoJ716dw4AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAMAwgLcCAACQH%2FB3AAAAAAAAAPoDWovrxYdjBwAAmA7QerAKAADANICnD0sBAADIDjgAPijZuQgZskEAAAAASUVORK5CYII%3D)](https://sblantipodi.github.io/glow_worm_luciferin)
[![Wiki](https://img.shields.io/website/https/sblantipodi.github.io/glow_worm_luciferin.svg?label=Wiki&down_color=red&down_message=offline&up_color=4bc51d&up_message=online&logo=read-the-docs
)](https://github.com/sblantipodi/firefly_luciferin/wiki)
[![GitHub version](https://img.shields.io/github/v/release/sblantipodi/firefly_luciferin.svg)](https://github.com/sblantipodi/firefly_luciferin/releases)
[![DPsoftware](https://img.shields.io/static/v1?label=DP&message=Software&color=orange)](https://www.dpsoftware.org)
[![Discord](https://img.shields.io/discord/747247942074892328.svg?logo=discord&logoColor=white&color=5865F2&label=Discord)](https://discord.gg/aXf9jeN)
[![PayPal](https://img.shields.io/badge/Support-PayPal-blue)](https://www.paypal.com/donate?hosted_button_id=ZEJM8ZLQW5E4A)

If you like **Luciferin**, give it a star, or fork it and contribute!

[![GitHub stars](https://img.shields.io/github/stars/sblantipodi/firefly_luciferin.svg?style=social&label=Star)](https://github.com/sblantipodi/firefly_luciferin/stargazers)
[![GitHub forks](https://img.shields.io/github/forks/sblantipodi/firefly_luciferin.svg?style=social&label=Fork)](https://github.com/sblantipodi/firefly_luciferin/network)
[![Downloads](https://img.shields.io/badge/dynamic/json?color=5865F2&label=downloads&query=%24.installs_total&url=https://dpsoftware.org/luciferin_download.out)](https://github.com/sblantipodi/firefly_luciferin/releases)
[![CI Build](https://github.com/sblantipodi/firefly_luciferin/actions/workflows/build.yml/badge.svg)](https://github.com/sblantipodi/firefly_luciferin/actions)
[![CodeQL Analysis](https://github.com/sblantipodi/firefly_luciferin/actions/workflows/codeql.yml/badge.svg)](https://github.com/sblantipodi/firefly_luciferin/actions/workflows/codeql.yml)

[![Watch Luciferin ambient lighting in action](https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/luciferin_monitor.png)](https://youtu.be/PO37JC7-Nn4?si=nxVYd5b_qlfqo6HP)
Click the image to watch Luciferin in action.

## Two capture modes, one lighting system

| Your setup                    | How it works                                                                                                                                                                                                               |
|-------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **PC gaming and desktop use** | Run Firefly on the Windows or Linux PC whose screen you want to capture. No capture card required: this is the recommended, most responsive setup for PC gaming.                                                           |
| **TV, console, or TV stick**  | Feed the HDMI source to both your TV and a USB capture card through an HDMI splitter. Firefly processes the captured video on a PC or Raspberry Pi, so you can enjoy ambient lighting without keeping a PC next to the TV. |

Firefly automatically detects whether a desktop is available. The **web interface is always available**, and a
**dedicated desktop interface** is available when a desktop environment is present. On a Raspberry Pi with limited RAM,
an installation without a desktop leaves more memory available for capture and processing.

[![Luciferin connection overview: direct PC screen capture, HDMI capture through a splitter and USB card, and optional satellite lighting](https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/luciferin_schema.jpg)](https://github.com/sblantipodi/firefly_luciferin/wiki/Quick-start)

## Key features

- **Hardware accelerated processing:** Best in class performance combined with **ultra low CPU/GPU usage**.
- Advanced algorithms for [**smooth color
  transitions**](https://github.com/sblantipodi/firefly_luciferin/wiki/Smoothing-color-transitions) and [**color
  correction**](https://github.com/sblantipodi/firefly_luciferin/wiki/Color-Grading-(Hue-Saturation-and-Lightness-tuning)).
- [**Adaptive gamma**](https://github.com/sblantipodi/firefly_luciferin/wiki/Color-Temperature-and-White-Balance#adaptive-gamma-correction) provides significantly improved color accuracy on both **SDR** and **HDR** content.
- [**HDR to SDR tone mapping**](https://github.com/sblantipodi/firefly_luciferin/wiki/HDR-to-SDR-and-LUT) adapts HDR color and brightness to your LEDs.
- [**Remote control**](https://github.com/sblantipodi/firefly_luciferin/wiki/Remote-Access#luciferin-web-interface): use Firefly from phone or desktop, and Glow Worm via its built in web interface.
- [**AI control through MCP**](https://github.com/sblantipodi/firefly_luciferin/wiki/MCP-and-AI-Agents): ask a compatible AI assistant to control Luciferin using natural language.
- **Home automation:** supports [**Home Assistant, MQTT, and
  Matter**](https://github.com/sblantipodi/firefly_luciferin/wiki/Home-Automation-configs), all optional for a basic setup. Use
  Matter to add it as a light in **Alexa**, **Google Home**, or other compatible systems.
- [**Multi monitor**](https://github.com/sblantipodi/firefly_luciferin/wiki/Multi-monitor-support) support with **single or multiple instances**.
- [**Surround lighting**](https://github.com/sblantipodi/firefly_luciferin/wiki/Surround-lighting-with-satellites) with satellites.
- [**Web browser firmware installer**](https://sblantipodi.github.io/glow_worm_luciferin/).
- [**Programmable firmware**](https://github.com/sblantipodi/firefly_luciferin/wiki/Supported-GPIO-and-Baud-Rate), change your microcontroller's settings on the fly.
- [**One click updates**](https://github.com/sblantipodi/firefly_luciferin/wiki/Luciferin-update-management) for both the PC software and firmware, keeping your entire setup up to date effortlessly.
- [**Automatic black bar detection**](https://github.com/sblantipodi/firefly_luciferin/wiki/Aspect-ratio) and aspect ratio adjustment for video content.
- Built for gamers, with **low overhead capture** designed to preserve smooth gameplay.
- Multi platform, [**Windows**](https://github.com/sblantipodi/firefly_luciferin/wiki/Installers-and-binaries) and [**Linux**](https://github.com/sblantipodi/firefly_luciferin/wiki/Linux-support) ready, supporting **x86 and ARM** architectures.
- Prefer a DIY build over a prebuilt board? Grab your soldering iron and use [**Luciferin’s official PCB**](https://github.com/sblantipodi/firefly_luciferin/wiki/Ready-to-print-PCB), without designing your own.
- Have a question? [**Ask the community**](https://discord.gg/aXf9jeN).

## Quick start

You can **download the Firefly Luciferin installer for Windows or
Linux [here](https://github.com/sblantipodi/firefly_luciferin/releases)**.  
The Linux version is also available on **[Flathub](https://flathub.org/apps/org.dpsoftware.FireflyLuciferin)**
and **[Snap Store](https://snapcraft.io/fireflyluciferin)** with full support for Pipewire and Wayland.

**Glow Worm Luciferin firmware can be flashed on your device using the**  
[![Web Installer](https://img.shields.io/website/https/sblantipodi.github.io/glow_worm_luciferin.svg?label=Web%20Installer&down_color=red&down_message=offline&up_color=4bc51d&up_message=online&logo=data%3Aimage%2Fpng%3Bbase64%2CiVBORw0KGgoAAAANSUhEUgAAAIAAAACACAMAAAD04JH5AAAAD1BMVEUAAAD%2F%2F%2F%2F%2F%2F%2F%2F%2FVyL%2F%2F%2F8bK2t7AAAAA3RSTlMAARYXuUDOAAAAhklEQVR42u3WyQ2AMAwEQAz9lxxCCRCuONHse2XPy3JsS98EAAAAAAAAQDpAfLywAgAADAuoJ716dw4AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAMAwgLcCAACQH%2FB3AAAAAAAAAPoDWovrxYdjBwAAmA7QerAKAADANICnD0sBAADIDjgAPijZuQgZskEAAAAASUVORK5CYII%3D)](https://sblantipodi.github.io/glow_worm_luciferin)

Why don't you build your own `Luciferin`?  
Get up and running in minutes with the [**Quick Start
guide**](https://github.com/sblantipodi/firefly_luciferin/wiki/Quick-start), or dive into the complete [
**Wiki**](https://github.com/sblantipodi/firefly_luciferin/wiki) for every feature and setting.
## Easy to learn, easy to use

Effortless setup with minimal configuration required, yet highly customizable to meet specific needs.

When a desktop environment is available, the dedicated desktop interface provides additional customization options,
while the web interface remains accessible.

<p align="center">
  <a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Quick-start#6-configure-the-source-controller-and-layout"><img alt="Firefly LED layout and network settings" src="https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/settings_1.png"></a>
</p>

<p align="center">
  <a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Surround-lighting-with-satellites"><img alt="Firefly lighting settings and the Manage Satellites dialog" src="https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/settings_2.png"></a>
</p>

<p align="center">
  <a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Multi-monitor-support"><img alt="Firefly capture and device settings with the multi-monitor menu open" src="https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/settings_3.png"></a>
</p>

[<img src="https://github.com/sblantipodi/firefly_luciferin/blob/master/data/img/test_image_anim_color.gif?raw=true">](https://youtu.be/j7IV9rQr7J8)

#### (click the image above to watch it on YouTube)

## Luciferin Official PCB

Luciferin works perfectly fine with your current hardware, but if you prefer, you can also consider building the
official PCB.

Unlike other prebuilt boards (which are also compatible with Luciferin), **the official PCB is upgradable!**

<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Ready-to-print-PCB"><img src="https://github.com/sblantipodi/glow_worm_luciferin/blob/master/assets/CAD_schematics/luciferin_official_pcb/img/PCB_front.jpg?raw=true"></a>  
<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Ready-to-print-PCB"><img src="https://github.com/sblantipodi/glow_worm_luciferin/blob/master/assets/CAD_schematics/luciferin_official_pcb/img/pre_after.jpg?raw=true"></a>

Prefer a DIY build over a prebuilt board? Grab your soldering iron and use [**Luciferin’s official
PCB**](https://github.com/sblantipodi/firefly_luciferin/wiki/Ready-to-print-PCB), without designing your own.

The Luciferin Official PCB requires a "D1 Mini format" board. With the new [**Luciferin Module for the Official PCB**](https://github.com/sblantipodi/firefly_luciferin/wiki/Ready-to-print-PCB#luciferin-module-for-the-official-pcb), you can use a smaller board, opening up more upgrade possibilities without the need to replace the PCB or redo any soldering or cabling.

<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Ready-to-print-PCB#luciferin-module-for-the-official-pcb"><img alt="Luciferin module for the official PCB" src="https://github.com/sblantipodi/firefly_luciferin/blob/master/data/img/pcb_noeth.jpg?raw=true"></a>

Explore [**other compatible hardware**](https://github.com/sblantipodi/firefly_luciferin/wiki/Compatible-Hardware), including
**supported prebuilt ready-to-use controllers**.

## Performance and hardware acceleration

Firefly Luciferin uses **hardware acceleration** to deliver responsive lighting with low CPU and GPU usage.  
Luciferin is deeply integrated with your operating system through a series of bindings to native libraries.   
This guarantees maximum efficiency and compatibility.

Depending on your operating system and hardware, supported technologies include  
**DirectX 12, OpenGL, Vulkan, Nvidia CUDA, Intel GPU acceleration, AMD ROCm HIP, SIMD (AVX, AVX2 and AVX512)**.

<p align="center">
  <a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Very-fast-capture#capture-and-controller-frame-rates"><img alt="Capture and LED controller frame rates" src="https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/info_screen.png"></a>
</p>

The FPS view shows how fast Firefly captures frames and how fast your LED controller processes them. For consistent
lighting, keep the capture rate within your controller’s capabilities and ensure a strong Wi-Fi signal when streaming
wirelessly.

Firefly Luciferin integrates GStreamer through [GStreamer Java](https://gstreamer.freedesktop.org/bindings/java.html)
bindings, combining native multimedia processing with hardware-accelerated capture for high performance and low resource
usage.

Explore [capture performance and benchmarks](https://github.com/sblantipodi/firefly_luciferin/wiki/Very-fast-capture).

## Luciferin Web Interfaces

Both Luciferin components expose a **Web Interface**, so you get full control of your lights from any browser, including
your phone.

- **Glow Worm Luciferin** (FULL firmware): control your lights straight from the browser, with no need for the Firefly
  Luciferin desktop client.
- **Firefly Luciferin**: besides the desktop app, it now offers its own web interface for full control from your phone
  or any browser.

<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Remote-Access#glow-worm-luciferin-web-interface"><img alt="Glow Worm Luciferin web interface" align="center" src="https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/web_interface.jpg?raw=true"></a>
<p> </p>   

<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Remote-Access#firefly-luciferin-web-interface"><img alt="Firefly Luciferin web interface" align="center" src="https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/web_interface_ff.jpg?raw=true"></a>
<p> </p>  

## Home Assistant integration

Luciferin can be easily integrated
in [Home Assistant](https://github.com/sblantipodi/firefly_luciferin/wiki/Home-Automation-configs).  
<br>
<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Home-Automation-configs#home-assistant-integration"><img alt="Luciferin controls in Home Assistant" align="center" src="https://github.com/sblantipodi/firefly_luciferin/blob/master/data/img/ha_luciferin.jpg?raw=true"></a>

Thanks to Matter over WiFi it can be easily integrated with Google Home and Alexa.

## Works with virtually every smart home system

Thanks to Matter over WiFi, Luciferin integrates with the major smart home ecosystems using a modern and standardized
local protocol.

<p align="center">
  <a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Home-Automation-configs#matter"><img alt="Matter smart home integration" src="https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/matter.jpg"></a>
</p>

Control your lighting through Alexa, Google Home, Apple Home, Smarthings and others.

## GlowStream advanced rendering pipeline

<p align="center">
  <a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Lossless-compression-and-overlay"><img alt="GlowStream" src="https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/gs1.png"></a>
</p>

[**Luciferin’s rendering
pipeline**](https://github.com/sblantipodi/firefly_luciferin/wiki/Color-Grading-(Hue-Saturation-and-Lightness-tuning))
is built for precision, visual fidelity, and **full HDR support**. Floating-point processing delivers smoother
gradients, minimizes rounding artifacts, and keeps color transformations consistent from capture to LED.

Once colors are computed, **GlowStream**, Luciferin's streaming protocol, carries them to your LEDs as fast as possible,
keeping **latency low**, **frame pacing steady**, and **frame rates high**.

<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Color-Grading-(Hue-Saturation-and-Lightness-tuning)#advanced-rendering-pipeline"><img alt="Color transitions with higher-precision processing" src="https://github.com/sblantipodi/firefly_luciferin/blob/master/data/img/adaptive_gamma_8_32bit.gif?raw=true"></a>

## HDR to SDR tonemap with LUT (Lookup Table)

Most affordable USB HDMI capture cards don't support HDR properly. When capturing HDR content, colors can appear
severely washed out, with reduced contrast and inaccurate brightness.

TV or monitor can display a wider brightness range than an LED strip. [**HDR to SDR tone mapping**](https://github.com/sblantipodi/firefly_luciferin/wiki/HDR-to-SDR-and-LUT
) adapts that range so the lighting keeps useful detail and colors instead of looking too dark or washed out.

<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/HDR-to-SDR-and-LUT"><img alt="HDR to SDR tone mapping comparison" src="https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/hdr_sdr_tonemap.gif"></a>

## Smoothing and Frame Generation

[**Luciferin’s Smoothing**](https://github.com/sblantipodi/firefly_luciferin/wiki/Smoothing-color-transitions) combines frame generation and Exponential Moving Average to create smoother LED color transitions and reduce flickering with both PC and HDMI capture, offering customizable settings to balance fluidity, responsiveness, and system load.

<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Smoothing-color-transitions#multi-frame-generation-using-linear-interpolation"><img alt="Linear interpolation for frame generation" align="center" src="https://github.com/sblantipodi/firefly_luciferin/blob/master/data/img/ema_framegen.png?raw=true"></a>

<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Smoothing-color-transitions#exponential-moving-average-ema"><img alt="Exponential moving average for smoothing color transitions" align="center" src="https://github.com/sblantipodi/firefly_luciferin/blob/master/data/img/ema.png?raw=true"></a>

## AI Agents and MCP (Model Context Protocol)

[**MCP (Model Context Protocol)**](https://github.com/sblantipodi/firefly_luciferin/wiki/MCP-and-AI-Agents) connects Firefly Luciferin to a wide range of AI tools and assistants that support this open standard.
Use your preferred MCP-compatible AI client to control lighting, adjust settings, and check connected devices through natural language.
This lets you integrate Firefly into your AI workflows and automate lighting tasks directly from your assistant.

<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/MCP-and-AI-Agents"><img alt="Firefly Luciferin MCP server" src="https://github.com/sblantipodi/firefly_luciferin/blob/master/data/img/mcpserver.jpg?raw=true"></a>

## Aspect Ratio

[**Automatic aspect ratio**](https://github.com/sblantipodi/firefly_luciferin/wiki/Aspect-ratio) settings keep the LEDs focused on the picture instead of black bars. They apply to both **PC screen capture and HDMI capture**, such as a widescreen movie on a TV.

<a href="https://github.com/sblantipodi/firefly_luciferin/wiki/Aspect-ratio#auto-aspect-ratio-detection"><img alt="Automatic aspect ratio detection" src="https://github.com/sblantipodi/firefly_luciferin/blob/master/data/img/asect_ratio.jpg?raw=true"></a>

## Web Installer and automatic updates

Flash **Glow Worm Luciferin firmware in a few clicks**, directly from a compatible browser on your desktop computer or
Android phone.  
Connect your ESP board with a USB data cable and open the [**Web
Installer**](https://sblantipodi.github.io/glow_worm_luciferin/).

**Automatic updates** are available for both the **Firefly Luciferin desktop app** and **Glow Worm Luciferin Full
firmware**.  
Firefly can update the firmware on connected controllers **over the air (OTA) via Wi-Fi**. See the [**update
guide**](https://github.com/sblantipodi/firefly_luciferin/wiki/Luciferin-update-management) for details.

[![Glow Worm Luciferin Web Installer showing the Full and Light firmware options](https://raw.githubusercontent.com/sblantipodi/firefly_luciferin/master/data/img/web_installer.jpg)](https://sblantipodi.github.io/glow_worm_luciferin/)

## Why doesn't Luciferin support WLED?

This is a question that comes up often online, so here is a clear answer. **WLED is an excellent firmware**, backed by a
great community.  
It is designed as a **universal LED controller**, with hundreds of features that go well beyond dynamic ambient
lighting.

Luciferin takes the opposite approach: **Glow Worm does one thing, and does it in a tailor-made way**. This allows
Luciferin to:

- **evolve the protocol freely**, without the constraints of a large installed base that has nothing to do with ambient
  lighting, whenever security, speed, or new technologies call for it.
- **optimize the protocol and the streaming pipeline** specifically for ambient lighting.
- **quickly adopt new hardware** and new networking and security features.
- offer a **one-click Web Installer** and **automatic updates**.

Glow Worm runs on the same hardware as WLED, so **there is no need to buy anything new**: if you already have a
compatible controller, you can flash Glow Worm on it in a few clicks with the [**Web
Installer**](https://sblantipodi.github.io/glow_worm_luciferin/). See the [**compatible
hardware**](https://github.com/sblantipodi/firefly_luciferin/wiki/Compatible-Hardware) list for details.

If you need a general-purpose controller for effects and automations, WLED remains a great choice.  
If your goal is **responsive ambient lighting that is easy to maintain**, Luciferin is built for exactly that, with
**purpose-built features** you won't find in a general-purpose firmware.

## Development & AI

Luciferin was born years before the AI boom. Today, its development also benefits from locally run models and frontier AI models as supporting tools.

Architecture, design, and code review remain human-led, alongside a substantial share of the code.


