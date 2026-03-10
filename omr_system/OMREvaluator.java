import java.io.BufferedReader;
import java.io.InputStreamReader;

public class OMREvaluator {

    public static void main(String[] args) {
        if (args.length < 2) {
            System.out.println("Usage: java OMREvaluator <path_to_image> <path_to_answer_key>");
            return;
        }

        String imagePath = args[0];
        String answerKeyPath = args[1];
        String pythonScriptPath = "omr_processor.py";

        System.out.println("Starting OMR Evaluation System...");
        System.out.println("Image Target : " + imagePath);
        System.out.println("Answer Key   : " + answerKeyPath);
        System.out.println("----------------------------------------");

        try {
            // Build the command to run the Python script process
            ProcessBuilder processBuilder = new ProcessBuilder(
                "python", pythonScriptPath, "--image", imagePath, "--key", answerKeyPath
            );

            // Redirect Error stream to Input stream to capture Python exceptions together
            processBuilder.redirectErrorStream(true);

            // Spawn the Python process
            Process process = processBuilder.start();

            // Setup a reader to capture Python's standard output stream
            BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
            StringBuilder output = new StringBuilder();
            String line;
            
            while ((line = reader.readLine()) != null) {
                output.append(line);
            }

            // Await execution completion
            int exitCode = process.waitFor();

            if (exitCode == 0) {
                System.out.println("Python Engine executed successfully.\n");
                // Captured JSON string from Python standard output
                String jsonResult = output.toString();
                parseAndDisplayResult(jsonResult);
            } else {
                System.out.println("Python Engine failed with Exit Code: " + exitCode);
                System.out.println("Error output:\n" + output.toString());
            }

        } catch (Exception e) {
            System.err.println("Fatal error while attempting to execute the Python script.");
            e.printStackTrace();
        }
    }

    /**
     * Parses the JSON output from python and prints results.
     * Note: In a production app, use Jackson/Gson instead of string manipulation.
     */
    private static void parseAndDisplayResult(String jsonString) {
        try {
            if (jsonString.contains("\"status\": \"success\"")) {
                int totalQs = extractInt(jsonString, "total_questions");
                int correct = extractInt(jsonString, "correct_answers");
                int wrong = extractInt(jsonString, "wrong_answers");
                double score = extractDouble(jsonString, "score");

                System.out.println("====== OMR EVALUATION RESULTS ======");
                System.out.println("Total Questions : " + totalQs);
                System.out.println("Correct Answers : " + correct);
                System.out.println("Wrong Answers   : " + wrong);
                System.out.printf("Final Score     : %.2f%%\n", score);
                System.out.println("====================================");
            } else if (jsonString.contains("\"error\"")) {
                System.out.println("ERROR: Python Engine returned an error -> " + extractString(jsonString, "error"));
            } else {
                System.out.println("Unexpected result format from Python Engine: " + jsonString);
            }
        } catch (Exception e) {
            System.out.println("Failed to parse the Python standard output data.");
            System.out.println("RAW Output: " + jsonString);
            e.printStackTrace();
        }
    }

    // Helper: Extrapolate int from Basic JSON Dictionary 
    private static int extractInt(String json, String key) {
        String searchKey = "\"" + key + "\": ";
        int startIndex = json.indexOf(searchKey) + searchKey.length();
        int endIndex = json.indexOf(",", startIndex);
        if (endIndex == -1) endIndex = json.indexOf("}", startIndex);
        return Integer.parseInt(json.substring(startIndex, endIndex).trim());
    }

    // Helper: Extrapolate double from Basic JSON Dictionary 
    private static double extractDouble(String json, String key) {
        String searchKey = "\"" + key + "\": ";
        int startIndex = json.indexOf(searchKey) + searchKey.length();
        int endIndex = json.indexOf(",", startIndex);
        if (endIndex == -1) endIndex = json.indexOf("}", startIndex);
        return Double.parseDouble(json.substring(startIndex, endIndex).trim());
    }
    
    // Helper: Extrapolate string from Basic JSON Dictionary 
    private static String extractString(String json, String key) {
        String searchKey = "\"" + key + "\": \"";
        int startIndex = json.indexOf(searchKey) + searchKey.length();
        int endIndex = json.indexOf("\"", startIndex);
        return json.substring(startIndex, endIndex);
    }
}
