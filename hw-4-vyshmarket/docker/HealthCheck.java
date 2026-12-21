import java.net.HttpURLConnection;
import java.net.URI;

public final class HealthCheck {
    private HealthCheck() {
    }

    public static void main(String[] args) {
        HttpURLConnection connection = null;
        int result = 1;
        try {
            String path = args.length > 1 ? args[1] : "/actuator/health/liveness";
            var endpoint = URI.create("http://127.0.0.1:" + args[0] + path);
            connection = (HttpURLConnection) endpoint.toURL().openConnection();
            connection.setConnectTimeout(2000);
            connection.setReadTimeout(2000);
            result = connection.getResponseCode() == 200 ? 0 : 1;
        } catch (Exception exception) {
            System.err.println("Health check failed: " + exception.getMessage());
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
        System.exit(result);
    }
}
