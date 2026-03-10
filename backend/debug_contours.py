import cv2
import numpy as np

img = cv2.imread(r'c:\omr-sheet-main\frontend\omr_sheet.png')
gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
blur = cv2.GaussianBlur(gray, (5, 5), 0)
_, thresh = cv2.threshold(blur, 0, 255, cv2.THRESH_BINARY_INV + cv2.THRESH_OTSU)

cnts, _ = cv2.findContours(thresh, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)

print(f"Image size: {img.shape}")
print(f"Total external contours: {len(cnts)}")
print()

# Sort by area descending
sorted_cnts = sorted(cnts, key=cv2.contourArea, reverse=True)

for i, c in enumerate(sorted_cnts[:40]):
    x, y, w, h = cv2.boundingRect(c)
    area = cv2.contourArea(c)
    perimeter = cv2.arcLength(c, True)
    circularity = (4 * 3.14159 * area) / (perimeter ** 2) if perimeter > 0 else 0
    aspect_ratio = w / float(h) if h > 0 else 0
    print(f"  #{i+1:2d}  area={area:8.0f}  x={x:4d} y={y:4d}  w={w:4d} h={h:4d}  AR={aspect_ratio:.2f}  circ={circularity:.3f}")

# Now try RETR_LIST (all contours including nested)
print("\n--- RETR_LIST contours ---")
cnts2, _ = cv2.findContours(thresh, cv2.RETR_LIST, cv2.CHAIN_APPROX_SIMPLE)
print(f"Total LIST contours: {len(cnts2)}")

# Filter for circle-like contours
circles = []
for c in cnts2:
    area = cv2.contourArea(c)
    if area < 50:
        continue
    perimeter = cv2.arcLength(c, True)
    if perimeter == 0:
        continue
    circularity = (4 * 3.14159 * area) / (perimeter ** 2)
    x, y, w, h = cv2.boundingRect(c)
    aspect_ratio = w / float(h) if h > 0 else 0
    if 0.6 < circularity < 1.3 and 0.7 < aspect_ratio < 1.3:
        circles.append((area, x, y, w, h, circularity))

circles.sort(key=lambda t: t[0], reverse=True)
print(f"Circle-like contours: {len(circles)}")
for i, (area, x, y, w, h, circ) in enumerate(circles[:30]):
    print(f"  #{i+1:2d}  area={area:8.0f}  x={x:4d} y={y:4d}  w={w:4d} h={h:4d}  circ={circ:.3f}")
