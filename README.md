# FTX‑1 Roam — WIP

Pilote un Yaesu FTX‑1 depuis Android via un serveur Windows relié au poste en USB. Le téléphone rejoint le PC par Tailscale et s’appaire en scannant le QR code de la fenêtre Windows. Cette préversion est en développement.

## Téléchargement

- [APK Android 8 ou ultérieur](https://github.com/F4NJU/ftx1-roam/releases/download/v0.2.1/FTX1-Roam-Android.apk)
- [Serveur portable Windows x64](https://github.com/F4NJU/ftx1-roam/releases/download/v0.2.1/FTX1-Roam-Windows-x64.zip)
- [Notes de la préversion WIP](https://github.com/F4NJU/ftx1-roam/releases/tag/v0.2.1)

## Mise en route

1. Connecte Windows et Android au même réseau Tailscale. Décompresse l’archive Windows en entier et lance `FTX1-Roam-Windows.exe`. Garde `_internal` à côté de l’exécutable.
2. Dans la fenêtre Windows, sélectionne l’IPv4 Tailscale du PC, le port CAT et l’entrée audio du poste. Pour essayer sans le Yaesu, coche **Simulation**.
3. Clique sur **Démarrer le serveur**. Sur Android, ouvre **Scanner le QR code** et cadre le code affiché sur le PC. Après une connexion réussie, **Reconnecter** réutilise l’accès mémorisé et chiffré sur le téléphone. **Accès → Oublier le poste** l’efface.

L’appli contrôle les deux VFO et leurs modes, affiche le S‑mètre et reçoit l’audio USB. Le PTT vocal avec le micro Android est désactivé par défaut. Le CAT et l’audio RX ont été testés sur un FTX‑1. Le QR a été décodé en test sur le PC et les coupures PTT ont été testées en simulation. Le scan avec la caméra d’un téléphone et l’émission réelle restent à valider.

[Guide de configuration et d’essai](GUIDE.md) · [Compilation et tests](BUILD.md)
