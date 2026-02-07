# POSRank Bridge

Production-ready Android Bridge app for POSRank/RestoRank POS with fast, reliable hardware support for thermal printers, cash drawer, and kitchen alerts.

## v3.0.0 - Device Pairing System

**Breaking Change**: This version introduces mandatory device pairing for security and multi-restaurant isolation.

### How Pairing Works

1. **Install App**: Install POSRank Bridge on your Android device
2. **Get Device ID**: Open the app → Settings → Copy the full Device ID
3. **Admin Pairs Device**: In web dashboard: System → Bridge Devices → Pair Device
4. **Auto-Configuration**: Once paired, the app automatically receives its configuration

### Key Changes from v2.x

- ❌ No more manual restaurant/location selection in app
- ❌ No more "Sync to Web" (configurations are read-only)
- ✅ Device ID is prominently displayed for easy copying
- ✅ Pairing status shows whether device is configured
- ✅ Restaurant/location assignment is controlled by admin only
- ✅ "Sync from Web" updates printers and settings from server

## Features

### Secure Device Pairing
- **Device ID**: Unique Android ID displayed for admin to register
- **Server-Controlled**: Restaurant/location assignment managed via web dashboard
- **Auto-Config**: Device automatically receives printers and role mappings
- **Pairing Enforcement**: Unpaired devices cannot access restaurant data

### Printing
- **Supported Types**: Kitchen (KOT), Bill (pre-payment), Receipt (post-payment), Review
- **Separate Templates**: Each print type has its own template format
- **Fast Direct Print**: No queue, no logs - prints immediately for speed
- **Connection Reuse**: Maintains printer connections for faster subsequent prints
- **Paper Width Support**: 58mm (32 chars) and 80mm (48 chars)

### Print Templates
- **Kitchen**: Items + notes, NO prices, large header, variant names, modifier options
- **Bill**: Pre-payment slip with totals, "BILL" header, "Please pay at counter"
- **Receipt**: Post-payment with payment method, PAID stamp, transaction ID, change
- **Review**: Short slip with review message (future feature)

### Cash Drawer
- **Open Drawer**: Quick button in navigation bar
- **Test Drawer**: Test button in settings per printer role
- **Auto-Open on Cash**: Optional toggle to open drawer after cash payments
- **ESC/POS Command**: Standard drawer pulse command (0x1B, 0x70, 0x00, 0x19, 0xFA)

### Kitchen Sound + TTS (Separate Toggles)
- **Kitchen Sound**: Beep notification on new kitchen orders
- **Kitchen TTS**: Voice announcement of order items
- **Independent Toggles**: Sound and TTS can be enabled/disabled separately
- **Kitchen Only**: Sound/TTS only triggers for Kitchen events, never for Bill/Receipt

### Settings
- **Device ID**: Full Device ID displayed for admin to copy and pair
- **Pairing Status**: Shows paired restaurant/location (read-only)
- **Role Mappings**: Assigned by server based on restaurant printers
- **Test Buttons**: Test Kitchen, Bill, Receipt, Drawer per role
- **Restart Service**: Restart print service without full app reinstall
- **Vibration Toggle**: Enable/disable device vibration on new orders
- **Auto-Print Toggle**: Enable/disable automatic print job polling
- **Sync from Web**: Pull latest printer configuration from server

## Architecture

```
┌─────────────────────────────────────────────────────┐
│                    MainActivity                      │
│  - WebView wrapper for RestoRank POS                │
│  - Bottom navigation (Home/Tables/Kitchen/Drawer)  │
│  - Quick sound toggle button                        │
└─────────────────────────────────────────────────────┘
                         │
                         ▼
┌─────────────────────────────────────────────────────┐
│               BridgeSettingsActivity                 │
│  - Restaurant/Location selector                      │
│  - Role Mappings (Kitchen/Bill/Receipt/Drawer)       │
│  - Sound/TTS toggles                                 │
│  - Test buttons per role                             │
│  - Sync to/from web                                  │
└─────────────────────────────────────────────────────┘
                         │
                         ▼
┌─────────────────────────────────────────────────────┐
│              PrinterSettingsActivity                 │
│  - Device Printers list (add/edit/delete)            │
│  - Printer connection testing                        │
│  - Paper width configuration                         │
└─────────────────────────────────────────────────────┘
                         │
                         ▼
┌─────────────────────────────────────────────────────┐
│                  PrinterManager                      │
│  - Device printers (device-level persistence)        │
│  - Role mappings (per restaurant/location)           │
│  - Settings persistence (SharedPreferences)          │
│  - Web sync API calls                                │
└─────────────────────────────────────────────────────┘
                         │
                         ▼
┌─────────────────────────────────────────────────────┐
│                   PrintService                       │
│  - Background foreground service                     │
│  - WebSocket for instant notifications               │
│  - Poll-based fallback for print jobs                │
│  - Direct ESC/POS printing                           │
└─────────────────────────────────────────────────────┘
                         │
                         ▼
┌─────────────────────────────────────────────────────┐
│                  VoiceManager                        │
│  - Kitchen beep sound (ToneGenerator)                │
│  - TTS voice announcements (TextToSpeech)            │
│  - Respects separate sound/TTS toggles               │
└─────────────────────────────────────────────────────┘
```

## Data Model

### Device Printer (device-level)
```kotlin
data class DevicePrinter(
    val id: String,              // UUID
    val nickname: String,        // Display name
    val connectionType: ConnectionType,  // NETWORK/USB/BLUETOOTH
    val ip: String,              // IP address for network
    val port: Int,               // Port (default 9100)
    val bluetoothAddress: String,
    val paperWidth: PaperWidth   // WIDTH_58MM or WIDTH_80MM
)
```

### Role Mapping (per restaurant/location/device)
```kotlin
data class RoleMapping(
    val restaurantId: String,
    val locationId: String,
    val deviceId: String,
    val role: PrinterRole,       // KITCHEN/BILL/RECEIPT/DRAWER
    val printerId: String        // References DevicePrinter.id
)
```

## Acceptance Tests

1. ✅ Add 2 printers once on device (device printers persist)
2. ✅ Restaurant A: map Kitchen/Receipt/Bill → tests print OK
3. ✅ Switch to Restaurant B: map roles → tests print OK (no re-adding printers)
4. ✅ Print kitchen from POS: prints fast + kitchen sound/TTS only if enabled
5. ✅ Print receipt/bill: prints fast, no sound/TTS
6. ✅ Drawer open/test works
7. ✅ No bridge banner/overlay covers POS UI
8. ✅ Offline: printing still works on local network

## Building

```bash
cd android-bridge
./gradlew assembleDebug
```

APK will be at `app/build/outputs/apk/debug/app-debug.apk`

## Setup

### Step 1: Build the APK

**Option A: Codemagic (Recommended)**
1. Push code to GitHub
2. Connect repo to [Codemagic](https://codemagic.io)
3. Download APK from build artifacts

**Option B: Android Studio**
1. Open project in Android Studio
2. Run `./gradlew assembleDebug`
3. Find APK at `app/build/outputs/apk/debug/`

### Step 2: Install on Android Device

1. Transfer APK to your Android phone/tablet
2. Enable "Install from unknown sources"
3. Tap APK to install

### Step 3: Pair Device (Admin Required)

1. Open the app → Tap **gear icon** (top right) → Bridge Settings
2. Copy the **Device ID** displayed on screen
3. In web dashboard: **System → Bridge Devices → Pair Device**
4. Paste the Device ID and select the restaurant
5. Click **Pair Device**

### Step 4: Sync Configuration

1. In the app, tap **Sync from Web** button
2. The app will receive its assigned restaurant and printers
3. Printers and role mappings are automatically configured
4. Test each role with the test buttons

## Theme

Uses RestoRank POS dark navy theme:
- Background: `#0F172A`
- Card: `#1E293B`
- Primary accent: `#82C9A1` (green)
- Secondary accent: `#F59E0B` (amber)
- Text: `#FFFFFF` / `#94A3B8` (muted)

## Requirements

- **Android 7.0+** (API 24)
- **WiFi network** same as thermal printers
- **Thermal printer** with network capability (ESC/POS compatible)

## Supported Printers

Most ESC/POS compatible thermal printers:
- Epson TM series
- Star Micronics
- Bixolon
- Xprinter
- SUNMI built-in printers
- Generic 58mm/80mm thermal printers

## License

MIT License - RestoRank.ai
