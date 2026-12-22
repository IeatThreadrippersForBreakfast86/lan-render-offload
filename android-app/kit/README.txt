LAN Render offline kit for Minecraft 1.21.1 + NeoForge 21.1.268 + LanRender 0.2.0
Built by the LAN Render Kit Android app or by MAKE-KIT-ZIP.bat on Windows.
The Windows 11 PC does not need internet. The kit includes the install script
and the latest mod jar for offline setup.

WHAT IS IN THIS FOLDER
  prism-pack.tar          Offline package for Prism Launcher on the Lubuntu laptop (libraries, assets, Java 21, patched NeoForge client files, LanRender mod with custom engine and config menu)
  install-local.sh        Installs the offline Prism profile from prism-pack.tar without the Windows PC
  lanrender-0.2.0.jar     Latest LanRender mod jar (also inside prism-pack.tar)
  prism-offline.exe       Package server and pairing helper for Windows
  START-HERE.bat          Starts the render receiver and the package server together
  lanrender-receiver.exe  LAN Render render receiver for the Windows 11 PC
  run-receiver.bat        Starts only the render receiver (for later sessions)

STEP 1 - WINDOWS 11 PC (no internet needed)
  Copy the kit ZIP here and unzip it. Double-click START-HERE.bat.
  If Windows Firewall asks, allow access on private networks.
  One window now runs the render receiver (port 25570) and the package server (port 25571).
  Keep this window open while you play. It shows the one-line install command and the one-line --pair-only command for the Lubuntu laptop.

STEP 2 - LUBUNTU LAPTOP (A8-6410, same LAN or Wi-Fi)
  This is the laptop that runs Prism and the LanRender mod. Close Prism Launcher.
  Open a terminal on the Lubuntu laptop and run the install line from the Windows 11 PC window:
    curl -fsSL http://WINDOWS-PC-IP:25571/install-a8.sh -o install-a8.sh && bash install-a8.sh
  The script downloads about 1.1 GB from the Windows 11 PC and sets up Prism on the Lubuntu laptop.
  It pairs the instance with the Windows 11 PC automatically and builds the last NeoForge client files
  on the Lubuntu laptop with Java 21. No internet is needed on the Lubuntu laptop.

  To install from this folder without the Windows PC, copy the unzipped folder to the Lubuntu laptop
  and run:
    bash install-local.sh
  This installs the profile in local mode (enabled=false) with the custom local engine.
  Add --host WINDOWS-PC-IP --token change-me to pair the new instance with the Windows 11 PC:
    bash install-local.sh --host 192.168.1.50 --token change-me
  Add --replace-instance to replace an existing LanRender-1.21.1 instance.
  Add --prism-dir DIR if Prism is in a non-standard folder.

  Already have the LanRender instance? Use the --pair-only command from the Windows window.
  It changes only the receiver address and token in config/lanrender.json.
  No package download and no reinstall.

STEP 3 - PLAY
  Start Prism Launcher on the Lubuntu laptop.
  Select LAN Render 1.21.1, open Launch, click Launch Offline, and open a single-player world.
  Keep the START-HERE.bat window open on the Windows 11 PC while you play.

  Local engine only: install with --local-engine or install-local.sh, then start Prism and open a world.
  The LanRender custom engine draws the terrain without the Windows 11 PC. Video quality is not lowered.
  No frame rate is guaranteed on the A8-6410.

STEP 4 - MOD CONFIG MENU
  In Minecraft, open Mods, select LAN Render Offload, and click Config.
  Change receiver host, port, token, offload, local terrain and limit options.
  Click Save to write config/lanrender.json and apply the values.
  Launch flags -Dlanrender.* override the file values.

STEP 5 - LATER SESSIONS
  Double-click START-HERE.bat to start both the receiver and the package server again.
  The paired instance keeps using the same Windows 11 PC address and token.
  If the Windows 11 PC address changed, run START-HERE.bat and the --pair-only command again.

TOKEN
  The default token is change-me. To use your own token, set LANRENDER_TOKEN before START-HERE.bat.
  START-HERE.bat passes that same token to the receiver and writes it into the pairing command.
