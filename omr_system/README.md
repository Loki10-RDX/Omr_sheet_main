# Java-Python OMR Evaluator System

This complete project demonstrates an end-to-end integration between **Java** and **Python** for an OMR (Optical Mark Recognition) system. Python utilizes its mathematical proficiency and libraries (`opencv`, `numpy`) to process sheet images, while Java operates the flow state and business constraints using `ProcessBuilder`.

## 1. How Python and Java Communicate (Inter-Process Communication)

The architecture is highly decoupled and utilizes Standard Streams to transport data:

1. **Java Process Spawning (`ProcessBuilder`)**: Java invokes the `ProcessBuilder` tool to start the OS-level python interpreter. It appends the input parameters directly as command-line arguments: `(--image target_img --key target_json)`.
2. **Python Execution Pipeline**: Built with Python `argparse`, the engine parses the launch arguments safely. It runs the computer vision algorithms on the passed targets.
3. **Data Emittance (JSON stdout)**: Python structures the grading result internally as a dictionary and executes `print(json.dumps(result))`. This outputs the dictionary payload to `stdout` instead of a file.
4. **Java Buffer Reading**: Java attaches a `BufferedReader` to the input stream of the Process. It blocks waiting until the Python process hits `sys.exit()` natively, and captures the JSON payload, unpacking it locally to render to the console.

## 2. Example OMR Input Format & Image Pipeline

Standard OMR sheets follow strict bounds using either **registration marks / timing tracks** (barcodes along the edge) or **corner anchor circles**. 
Our python mockup defines the standard pipeline utilizing openCV functions (`cv2.Canny`, `cv2.GaussianBlur`). In production templates, the input format typically involves:
1. Grayscaling and Canny Edge Detection to locate shapes.
2. A four-point perspective wrap using `cv2.findContours` mapped onto four reference corner squares.
3. Looping through specifically bounded (X, Y) pixel coordinates that correspond to bubble locations (A, B, C, D).

## 3. Libraries

- **Python**: Ensure you have OpenCV installed.
  ```bash
  pip install opencv-python numpy
  ```
- **Java**: Valid standard JDK 8+ environment.

## 4. Run Instructions

**Step 1**: Compile the Java file
```bash
javac OMREvaluator.java
```

**Step 2**: Generate a mock image for testing (Since pure raw text files crash OpenCV)
```bash
python -c "import numpy as np; import cv2; cv2.imwrite('sample_omr.jpg', np.zeros((100, 100, 3), dtype=np.uint8))"
```

**Step 3**: Execute the System Target
```bash
java OMREvaluator sample_omr.jpg answer_key.json
```
