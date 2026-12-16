Swarm 1.5.5: Privacy and security fixes.

- In Strict mode, searching, saved searches, RSS feeds and the built-in browser now wait for a VPN too, like downloads, and the screen says why
- A VPN app that doesn't hide your address (an ad blocker, firewall or traffic monitor) no longer counts as a VPN, and a notification says why
- Local discovery and opening a port on your router (UPnP, NAT-PMP) are off. They showed which torrents were running to everyone on the same Wi-Fi
- Looking at a search result's file list joins its swarm for a few seconds, so without a VPN Swarm asks first
- Sources and feeds that start with http:// are flagged as not encrypted, with the https:// address offered when the site has it
- Saving a backup file says first that it isn't encrypted

Installs over the earlier version and keeps everything.
