import cv2
import numpy as np
import pytesseract
import os
import re

# Configure Tesseract path
TESS_PATH = r'C:\Program Files\Tesseract-OCR\tesseract.exe'
if os.path.exists(TESS_PATH):
    pytesseract.pytesseract.tesseract_cmd = TESS_PATH

def test_ocr():
    # Create white image with some text
    img = np.ones((100, 500), dtype=np.uint8) * 255
    cv2.putText(img, "REGISTER NUMBER: 1234567890", (10, 60), cv2.FONT_HERSHEY_SIMPLEX, 1, (0, 0, 0), 2)
    
    # Save it
    cv2.imwrite('/tmp/test_ocr.png', img)
    
    # Process
    gray = cv2.imread('/tmp/test_ocr.png', 0)
    h, w = gray.shape
    gray_res = cv2.resize(gray, (w * 3, h * 3), interpolation=cv2.INTER_CUBIC)
    _, thresh = cv2.threshold(gray_res, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)
    
    config = r'--oem 3 --psm 6 -c tessedit_char_whitelist=0123456789'
    text = pytesseract.image_to_string(thresh, config=config)
    digits = re.sub(r'[^0-9]', '', text)
    
    print(f"Extracted digits: {digits}")
    if digits == "1234567890":
        print("OCR SUCCESS")
    else:
        print("OCR FAILURE")

if __name__ == "__main__":
    test_ocr()
