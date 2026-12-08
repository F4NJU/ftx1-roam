# Guide FTX‑1 Roam

## Régler le serveur Windows

Branche le port USB de données du FTX‑1 au PC. Installe le pilote VCP Yaesu si nécessaire. Dans le serveur, choisis l’**Enhanced COM Port**. La configuration initiale utilise **38 400 bauds, 8N1** sur CAT‑1. Si tu as modifié ces réglages sur le poste, ajuste `baud` ou `stop_bits` dans le fichier `station.json` avec le serveur arrêté.

Choisis ensuite l’entrée d’enregistrement Windows du codec USB pour l’écoute. Le poste détermine ce qui arrive sur la sortie audio USB. Le serveur lit le canal gauche lorsque le périphérique propose deux canaux. Le numéro du périphérique peut changer après un débranchement.

[Téléchargements Yaesu](https://www.yaesu.com/product-detail.aspx?CatName=HF+Transceiver+-+Amplifier&Model=FTX-1+Series) · [Manuel CAT du FTX‑1](https://www.yaesu.com/Files/4CB893D7-1018-01AF-FA97E9E9AD48B50C/FTX-1_CAT_OM_ENG_2508-C.pdf)

## Réserver l’accès au téléphone

Le QR code donne accès au serveur. Il s’affiche localement et se masque dès qu’un téléphone se connecte. Le serveur écoute sur l’IPv4 Tailscale configurée. Laisse la redirection de ports de ta box désactivée. Si Windows bloque le flux, autorise la connexion entrante TCP uniquement sur le port configuré, depuis l’adresse Tailscale du téléphone.

[Tailscale sur Windows](https://tailscale.com/docs/install/windows) · [Tailscale sur Android](https://tailscale.com/docs/install/android)

## Essayer le PTT après la réception

Sur le FTX‑1, sélectionne la source de modulation `USB` pour le mode vocal choisi et laisse le VOX et le `RPTT SELECT` RTS/DTR désactivés pour l’essai. Règle le `TX TIME OUT TIMER` du FTX‑1 sur **1 minute**. Le PTT logiciel fonctionne sur MAIN en SSB, AM et FM analogique avec le split désactivé.

Arrête le serveur, sélectionne la sortie de lecture du codec USB et coche **Autoriser le PTT**. Redémarre le serveur. Lors du premier essai, reste près du poste et utilise une charge fictive adaptée. Autorise le micro sur Android, puis maintiens le bouton PTT. Vérifie que le poste indique TX, que l’audio module et que le relâchement ramène le poste en réception. Refais l’essai en coupant Tailscale pendant un appui.

Le serveur demande le retour RX si les trames micro s’arrêtent pendant environ **750 ms**, à la fermeture de la connexion ou au bout de **55 s** d’émission continue. L’appli relâche également le PTT quand elle perd le focus et se déconnecte lorsqu’elle passe en arrière-plan. En cas de panne du PC ou de débranchement USB en TX, le temporisateur interne du Yaesu sert de secours.

[Manuel avancé Yaesu](https://www.yaesu.com/Files/4CB893D7-1018-01AF-FA97E9E9AD48B50C/FTX-1_AM_ENG_2506-B.pdf)
