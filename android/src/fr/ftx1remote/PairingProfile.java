package fr.ftx1remote;

final class PairingProfile {
    final String host;
    final int port;
    final String token;

    PairingProfile(String host, int port, String token) {
        if (host == null || !host.matches("[A-Za-z0-9][A-Za-z0-9.-]{0,252}")
            || port < 1 || port > 65535 || token == null || !token.matches("[!-~]{24,256}")) {
            throw new IllegalArgumentException("Adresse, port ou code privé invalide.");
        }
        this.host = host;
        this.port = port;
        this.token = token;
    }

    String encode() {
        return "FTX1:1:" + host + ":" + port + ":" + token;
    }

    static PairingProfile parse(String text) {
        if (text == null || text.length() > 560) throw new IllegalArgumentException("QR code invalide.");
        String[] parts = text.split(":", 5);
        if (parts.length != 5 || !parts[0].equals("FTX1") || !parts[1].equals("1")) {
            throw new IllegalArgumentException("QR code FTX-1 Roam attendu.");
        }
        return new PairingProfile(parts[2], Integer.parseInt(parts[3]), parts[4]);
    }
}
