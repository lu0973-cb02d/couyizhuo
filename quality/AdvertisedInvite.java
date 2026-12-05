import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.awt.image.BufferedImage;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import javax.imageio.ImageIO;

/** Cross-check a rendered room invitation against the servicelist and response captured by an independent BLE scanner. */
public final class AdvertisedInvite {
    private static boolean contains(byte[] capture, byte[] field) {
        for (int i = 0; i <= capture.length - field.length; i++) {
            if (Arrays.equals(capture, i, i + field.length, field, 0, field.length)) return true;
        }
        return false;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 3) throw new IllegalArgumentException("Pass the invitation screenshot, bounds text and optionally a BLE capture");
        int[] bounds = Arrays.stream(Files.readString(Path.of(args[1])).trim().split("\\s+")).mapToInt(Integer::parseInt).toArray();
        BufferedImage image = ImageIO.read(Path.of(args[0]).toFile());
        int w = bounds[2] - bounds[0], h = bounds[3] - bounds[1];
        int[] pixels = image.getRGB(bounds[0], bounds[1], w, h, null, 0, w);
        var binary = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w, h, pixels)));
        URI link = URI.create(new QRCodeReader().decode(binary).getText());
        if (!"kboard".equals(link.getScheme()) || !"room".equals(link.getHost()) ||
                !link.getRawPath().matches("/[0-9]{4}/ble/[a-f0-9]{14}")) throw new AssertionError("Unexpected room invitation " + link);
        if (args.length == 2) {
            System.out.println(link);
            return;
        }
        String[] fields = link.getRawPath().split("/");
        byte[] uuid = HexFormat.of().parseHex("f0a12196752a6584d54c12b698c43c64");
        byte[] list = ByteBuffer.allocate(18).put((byte) 17).put((byte) 7).put(uuid).array();
        byte[] packet = Files.readAllBytes(Path.of(args[2]));
        if (!contains(packet, list)) {
            list[1] = 6;
            if (!contains(packet, list)) throw new AssertionError("Scanner did not record the room service UUID");
        }
        byte[] record = ByteBuffer.allocate(31).put((byte) 30).put((byte) 0x21).put(uuid)
                .put((byte) 1).put((byte) 0).put(fields[1].getBytes(StandardCharsets.US_ASCII))
                .put(HexFormat.of().parseHex(fields[3])).array();
        if (!contains(packet, record)) throw new AssertionError("Scanner did not record the invitation's exact room data");
        System.out.println("PASS Rendered QR and independent Bluetooth discovery agree on service UUID, protocol v1, game, room " + fields[1] + " and instance " + fields[3]);
    }
}
