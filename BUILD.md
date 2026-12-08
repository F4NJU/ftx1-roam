# Compilation et tests

## Android

Le projet utilise un JDK 17 ou 21, la plateforme Android 35 et les build-tools 35.0.0. Le JAR ZXing Core 3.5.4 est fourni dans `android/lib` avec sa licence Apache 2.0.

```powershell
.\android\build.ps1 -Sdk <dossier-sdk> -Jdk <dossier-jdk>
```

Le script génère un APK de développement. Pour construire une mise à jour compatible avec une installation donnée, signe-la avec la même clé.

## Windows

Installe Python 3.14 x64 avec Tkinter.

```powershell
py -3.14 -m pip install pyserial==3.5 sounddevice==0.5.5 segno==1.6.6 pyinstaller==6.22.0
py -3.14 -m PyInstaller --onedir --windowed --name FTX1-Roam-Windows --exclude-module numpy windows/station_window.py
py -3.14 -m unittest discover -s windows -p test_station.py -v
```

Le serveur en ligne de commande reste disponible via `windows/station.py`.

## Protocole local

Le QR code encode `FTX1:1:adresse:port:token`. Segno génère le QR sous Windows. ZXing le lit sur Android. Le protocole TCP utilise un octet de type et deux octets de longueur en ordre réseau. Les trames de type 1 contiennent du JSON UTF‑8, avec un message initial `hello` incluant `version: 1` et le `token`. Les trames de type 2 transportent 20 ms de PCM signé 16 bits little-endian, mono, à 48 kHz. Tailscale chiffre le transport à distance. Le serveur accepte une session à la fois.
