package pool.party.feral.utility;

import com.google.common.io.ByteStreams;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.render.texture.TextureUtil;

public class NetworkUtils {
    public static String API_KEY = "";
    private static final int MAX_TEXT_BYTES = 8 * 1024 * 1024;
    private static final int MAX_IMAGE_HOPS = 10;
    private static final Pattern OGP_IMAGE_REGEX =
            Pattern.compile("<meta property=\"(?:og:image|twitter:image)\" content=\"(?<url>.+?)\".*?/?>");
    private static final Pattern IMG_TAG_REGEX = Pattern.compile("<img.*?src=\"(?<url>.+?)\".*?>");
    public static final String CHROME_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    public static boolean isHypixelKeyValid(String ak) {
        String contents = getTextFromURL("https://api.hypixel.net/key?key=" + ak, false);
        return !contents.isEmpty() && !contents.contains("Invalid");
    }

    private static void setTimeouts(HttpURLConnection connection) {
        if (connection.getConnectTimeout() == 0) connection.setConnectTimeout(5000);
        if (connection.getReadTimeout() == 0) connection.setReadTimeout(10000);
    }

    private static byte[] readTextBody(InputStream input) throws IOException {
        // Check a byte past the limit so a truncated response is never executed as a script.
        byte[] body = ByteStreams.toByteArray(ByteStreams.limit(input, MAX_TEXT_BYTES + 1));
        if (body.length > MAX_TEXT_BYTES) throw new IOException("Text response too large");
        return body;
    }

    public static String getTextFromURL(String url, boolean appendNewline) {
        try {
            return getTextFromConnection((HttpURLConnection) new URL(url).openConnection(), appendNewline);
        } catch (IOException | ClassCastException ignored) {
            return "";
        }
    }

    public static String getTextFromConnection(HttpURLConnection connection, boolean appendIndent) {
        if (connection == null) return "";
        try {
            setTimeouts(connection);
            try (InputStream input = connection.getInputStream();
                    BufferedReader reader =
                            new BufferedReader(new InputStreamReader(new ByteArrayInputStream(readTextBody(input))))) {
                StringBuilder result = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    result.append(line);
                    if (appendIndent) result.append('\n');
                }
                return result.toString();
            }
        } catch (IOException ignored) {
            return "";
        } finally {
            connection.disconnect();
        }
    }

    public static BufferedImage getImageFromURL(String urlString) {
        try {
            URL url = new URL(urlString);
            Set<String> visited = new HashSet<>();
            while (visited.size() < MAX_IMAGE_HOPS && visited.add(url.toExternalForm())) {
                HttpURLConnection connection = (HttpURLConnection) url.openConnection();
                try {
                    setTimeouts(connection);
                    connection.setUseCaches(true);
                    connection.setInstanceFollowRedirects(false);
                    connection.setRequestProperty("User-Agent", CHROME_USER_AGENT);
                    connection.setRequestProperty("Accept", "text/html, image/*");
                    if (url.getHost().contains("imgur")) {
                        connection.setRequestProperty("Referer", "https://imgur.com/");
                    }

                    int responseCode = connection.getResponseCode();
                    if (responseCode >= 300 && responseCode < 400) {
                        String location = connection.getHeaderField("Location");
                        if (location == null || location.isEmpty()) return null;
                        url = new URL(url, location);
                        continue;
                    }
                    try (InputStream input = connection.getInputStream()) {
                        String contentType = connection.getContentType();
                        if (contentType != null && contentType.startsWith("image")) {
                            return TextureUtil.readImage(input);
                        }
                        String body = new String(readTextBody(input), StandardCharsets.UTF_8);
                        Matcher matcher = OGP_IMAGE_REGEX.matcher(body);
                        if (!matcher.find()) {
                            matcher = IMG_TAG_REGEX.matcher(body);
                            if (!matcher.find()) return null;
                        }
                        url = new URL(url, matcher.group("url"));
                    }
                } finally {
                    connection.disconnect();
                }
            }
        } catch (IOException | ClassCastException ignored) {
            return null;
        }
        return null;
    }
}
