#!/usr/bin/env python3
# pyre-ignore-all-errors
"""
Professional OMR Sheet Analyzer
================================
Detects filled bubbles using OpenCV, extracts:
  - Student register number (via OCR or digit-bubble grid)
  - Answers per question
  - Score: +1 correct | -1 wrong | 0 unattempted

Usage:
  python analyzer.py <image_path> [--answer-key <key.json>] [--layout <layout.json>]
"""

import sys
import cv2
import numpy as np
import json
import os
import argparse
import tempfile
import re
from pathlib import Path

# Try to import pytesseract for register number OCR
try:
    import pytesseract
    # Default Tesseract path on Windows
    TESS_PATH = r'C:\Program Files\Tesseract-OCR\tesseract.exe'
    if os.path.exists(TESS_PATH):
        pytesseract.pytesseract.tesseract_cmd = TESS_PATH
    HAS_TESSERACT = True
except ImportError:
    HAS_TESSERACT = False


# ─────────────────────────────────────────────────────────────────────────────
#  IMAGE PREPROCESSING
# ─────────────────────────────────────────────────────────────────────────────

def preprocess_image(image):
    """Grayscale → blur → Otsu threshold (better for clean sheets)."""
    gray = cv2.cvtColor(image, cv2.COLOR_BGR2GRAY)
    blurred = cv2.GaussianBlur(gray, (5, 5), 0)
    _, thresh = cv2.threshold(blurred, 0, 255, cv2.THRESH_BINARY_INV + cv2.THRESH_OTSU)
    return gray, thresh


def order_points(pts):
    """Order 4 corner points as: top-left, top-right, bottom-right, bottom-left."""
    pts = pts.reshape(4, 2).astype(np.float32)
    rect = np.zeros((4, 2), dtype=np.float32)
    s = pts.sum(axis=1)
    rect[0] = pts[np.argmin(s)]
    rect[2] = pts[np.argmax(s)]
    diff = np.diff(pts, axis=1)
    rect[1] = pts[np.argmin(diff)]
    rect[3] = pts[np.argmax(diff)]
    return rect


def perspective_transform(image, pts):
    """Warp the sheet to a flat, frontal view."""
    rect = order_points(pts)
    tl, tr, br, bl = rect
    width_a  = np.linalg.norm(br - bl)
    width_b  = np.linalg.norm(tr - tl)
    max_width = max(int(width_a), int(width_b))
    height_a  = np.linalg.norm(tr - br)
    height_b  = np.linalg.norm(tl - bl)
    max_height = max(int(height_a), int(height_b))
    dst = np.array([
        [0, 0], [max_width - 1, 0],
        [max_width - 1, max_height - 1], [0, max_height - 1]
    ], dtype=np.float32)
    M = cv2.getPerspectiveTransform(rect, dst)
    return cv2.warpPerspective(image, M, (max_width, max_height))


def find_sheet_contour(thresh):
    """Find the largest 4-sided contour (the OMR sheet boundary)."""
    contours, _ = cv2.findContours(thresh.copy(), cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    contours = sorted(contours, key=cv2.contourArea, reverse=True)[:10]  # type: ignore
    for c in contours:
        peri = cv2.arcLength(c, True)
        approx = cv2.approxPolyDP(c, 0.02 * peri, True)
        if len(approx) == 4:
            return approx
    return None


# ─────────────────────────────────────────────────────────────────────────────
#  BUBBLE DETECTION HELPERS
# ─────────────────────────────────────────────────────────────────────────────

def get_circle_contours(thresh, min_area=500, max_area=50000):
    """
    Find all circle-like contours using RETR_LIST (finds nested contours too).
    Filters by area, aspect ratio, AND circularity to reject text/borders.
    """
    contours, _ = cv2.findContours(thresh.copy(), cv2.RETR_LIST, cv2.CHAIN_APPROX_SIMPLE)
    circles = []
    for c in contours:
        area = cv2.contourArea(c)
        if area < min_area or area > max_area:
            continue
        perimeter = cv2.arcLength(c, True)
        if perimeter == 0:
            continue
        circularity = (4 * 3.14159 * area) / (perimeter ** 2)
        x, y, w, h = cv2.boundingRect(c)
        aspect = w / float(h) if h > 0 else 0
        # Must be roughly circular
        if circularity > 0.70 and 0.70 <= aspect <= 1.40:
            circles.append(c)
    return circles


def fill_ratio(gray, contour):
    """
    Fraction of the bubble area covered by dark pixels.
    Uses a simple fixed threshold (127) instead of per-ROI Otsu,
    which gives much clearer separation between filled and unfilled.
    """
    mask = np.zeros(gray.shape, dtype=np.uint8)
    cv2.drawContours(mask, [contour], -1, 255, -1)
    total = cv2.countNonZero(mask)
    if total == 0:
        return 0.0
    # Count pixels darker than 127 inside the contour
    _, binary = cv2.threshold(gray, 127, 255, cv2.THRESH_BINARY)
    dark_pixels = total - cv2.countNonZero(cv2.bitwise_and(binary, mask))
    return dark_pixels / total


def group_into_rows(contours_with_data, tol_y):
    """Cluster contours into horizontal rows based on their y-center."""
    if not contours_with_data:
        return []
    contours_with_data.sort(key=lambda d: d["cy"])
    rows = []
    current_row = [contours_with_data[0]]
    for item in contours_with_data[1:]:
        if abs(item["cy"] - current_row[-1]["cy"]) <= tol_y:
            current_row.append(item)
        else:
            rows.append(sorted(current_row, key=lambda d: d["cx"]))  # type: ignore
            current_row = [item]
    if current_row:
        rows.append(sorted(current_row, key=lambda d: d["cx"]))  # type: ignore
    return rows


def make_contour_data(gray, contours, threshold):
    """Augment each contour with its bounding rect, center, and fill ratio."""
    data = []
    for c in contours:
        x, y, w, h = cv2.boundingRect(c)
        cx = x + w // 2
        cy = y + h // 2
        fr = fill_ratio(gray, c)
        data.append({
            "contour": c,
            "x": x, "y": y, "w": w, "h": h,
            "cx": cx, "cy": cy,
            "fill": fr,
            "filled": fr >= threshold
        })
    return data


def deduplicate_circles(data, overlap_threshold=0.5):
    """
    Remove duplicate/nested circles. When two circles overlap significantly,
    keep only the OUTER one (larger area).
    """
    if not data:
        return data

    # Sort by area descending (largest first)
    sorted_data = sorted(data, key=lambda d: d["w"] * d["h"], reverse=True)
    keep = []

    for item in sorted_data:
        is_duplicate = False
        for kept in keep:
            # Check if centers are close (one is inside the other)
            dist = ((item["cx"] - kept["cx"]) ** 2 + (item["cy"] - kept["cy"]) ** 2) ** 0.5
            max_radius = max(item["w"], item["h"], kept["w"], kept["h"]) / 2
            if dist < max_radius * overlap_threshold:
                is_duplicate = True
                break
        if not is_duplicate:
            keep.append(item)

    return keep


# ─────────────────────────────────────────────────────────────────────────────
#  REGISTER NUMBER EXTRACTION (OCR and Bubble-based)
# ─────────────────────────────────────────────────────────────────────────────

def extract_register_number_bubbles(gray, thresh, layout):
    """
    Search for a 10x10 (or similar) grid of bubbles representing the register number.
    Returns the digits as a string or None if no grid found.
    """
    reg_digits = layout.get("register_digits", 10)
    min_area   = layout.get("min_bubble_area", 500)
    max_area   = layout.get("max_bubble_area", 50000)
    threshold  = layout.get("bubble_fill_threshold", 0.35)
    tol_y      = layout.get("tolerance_y", 20)

    # Looking in the top half for the register grid
    circles = get_circle_contours(thresh, min_area, max_area)
    if not circles:
        return None

    data = make_contour_data(gray, circles, threshold)
    data = deduplicate_circles(data, overlap_threshold=0.6)
    
    # Sort into rows
    rows = group_into_rows(data, tol_y)
    
    # A register grid usually has 'reg_digits' (e.g. 10) columns.
    # We look for rows that have exactly 'reg_digits' bubbles.
    reg_candidate_rows = [r for r in rows if len(r) == reg_digits]
    
    if len(reg_candidate_rows) < 5: # Typical 0-9 grid has 10 rows
        return None

    # Sort rows by Y
    reg_candidate_rows.sort(key=lambda r: r[0]["cy"])
    
    # We now have X rows, each with 10 bubbles.
    # For each column (digit position), find which row (0-9) has the highest fill.
    digits = [""] * reg_digits
    for col in range(reg_digits):
        max_f = threshold
        best_row = -1
        for row_idx, row in enumerate(reg_candidate_rows):
            # Sort row by X to ensure columns align
            row_sorted = sorted(row, key=lambda d: d["cx"])
            if col < len(row_sorted):
                bubble = row_sorted[col]
                if bubble["fill"] > max_f:
                    max_f = bubble["fill"]
                    best_row = row_idx
        
        if best_row != -1:
            # Map row index to digit. Often OMR grids are 0-9 top-to-bottom.
            # If the grid has more than 10 rows, we might need a better mapping.
            digits[col] = str(best_row % 10)
    
    result = "".join(digits)
    return result if result else None

def extract_register_number_ocr(gray):
    """
    Use OCR to read the register number from the top portion of the sheet.
    Falls back to 'UNKNOWN' if OCR is unavailable or doesn't find digits.
    """
    if not HAS_TESSERACT:
        sys.stderr.write("[PY] pytesseract not available, skipping OCR\n")
        return "UNKNOWN"

    try:
        # Pre-process for OCR: Upscale and threshold
        h, w = gray.shape
        gray_res = cv2.resize(gray, (w * 3, h * 3), interpolation=cv2.INTER_CUBIC)
        # Apply slight blur to smooth edges after resize
        blurred = cv2.GaussianBlur(gray_res, (3, 3), 0)
        _, thresh = cv2.threshold(blurred, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)

        # Try different Page Segmentation Modes (PSM)
        # 6: Assume a single uniform block of text.
        # 7: Treat the image as a single text line.
        # 8: Treat the image as a single word.
        configs = [
            r'--oem 3 --psm 6 -c tessedit_char_whitelist=0123456789',
            r'--oem 3 --psm 7 -c tessedit_char_whitelist=0123456789',
            r'--oem 3 --psm 8 -c tessedit_char_whitelist=0123456789'
        ]

        best_digits = ""
        for config in configs:
            text = pytesseract.image_to_string(thresh, config=config)
            digits = re.sub(r'[^0-9]', '', text)
            sys.stderr.write(f"[PY] OCR mode attempt: extracted '{digits}'\n")
            if len(digits) > len(best_digits):
                best_digits = digits
            # If we find a 10-digit number (standard), we can stop
            if len(digits) >= 10:
                break

        return best_digits if best_digits else "UNKNOWN"
    except Exception as e:
        sys.stderr.write(f"[PY] OCR error: {e}\n")
        return "UNKNOWN"


# ─────────────────────────────────────────────────────────────────────────────
#  ANSWER EXTRACTION
# ─────────────────────────────────────────────────────────────────────────────

OPTION_LABELS = ["A", "B", "C", "D", "E"]


def extract_answers(gray, thresh, layout):
    """
    Extract the selected answer for every question.
    Uses RETR_LIST + circularity filter to find circles, then groups into rows.
    For each row, the bubble with the highest fill ratio is the selected answer.
    Returns dict: {"1": "A", "2": "", ...}  — empty string = unattempted.
    """
    total_questions = layout.get("total_questions", 100)
    num_options     = layout.get("options_per_question", 4)
    min_area        = layout.get("min_bubble_area", 500)
    max_area        = layout.get("max_bubble_area", 50000)
    threshold       = layout.get("bubble_fill_threshold", 0.35)
    tol_y           = layout.get("tolerance_y", 20)

    # Find all circle-like contours
    circles = get_circle_contours(thresh, min_area, max_area)
    sys.stderr.write(f"[PY] Answer section: found {len(circles)} circle contours\n")

    if not circles:
        return {str(i + 1): "" for i in range(total_questions)}

    data = make_contour_data(gray, circles, threshold)

    # Deduplicate nested circles (outer + inner)
    data = deduplicate_circles(data, overlap_threshold=0.6)
    sys.stderr.write(f"[PY] Answer section: {len(data)} after deduplication\n")

    # Group into rows
    rows = group_into_rows(data, tol_y)
    sys.stderr.write(f"[PY] Answer section: grouped into {len(rows)} rows\n")

    # Keep only rows that have the expected number of options (with tolerance)
    answer_rows = [r for r in rows if len(r) == num_options]

    # If strict filter returns nothing, fall back to rows with ≥2 bubbles
    if not answer_rows:
        answer_rows = [r for r in rows if 2 <= len(r) <= num_options + 2]

    sys.stderr.write(f"[PY] Answer section: validated {len(answer_rows)} rows as questions\n")

    # Limit to total_questions rows
    answer_rows = answer_rows[:int(total_questions)]  # type: ignore

    answers = {}
    for i, row in enumerate(answer_rows):
        q_num = str(i + 1)
        row_sorted = sorted(row, key=lambda d: d["cx"])

        # Find the bubble with highest fill ratio
        selected = ""
        max_fill = threshold
        for j, item in enumerate(row_sorted[:int(num_options)]):  # type: ignore
            if item["fill"] > max_fill:
                max_fill = item["fill"]
                selected = OPTION_LABELS[j] if j < len(OPTION_LABELS) else str(j + 1)
        answers[q_num] = selected

    # Fill remaining questions with empty
    for i in range(len(answer_rows), total_questions):
        answers[str(i + 1)] = ""

    return answers


# ─────────────────────────────────────────────────────────────────────────────
#  SCORING ENGINE
# ─────────────────────────────────────────────────────────────────────────────

def calculate_score(student_answers, answer_key):
    """
    Score rules:
      +1  → correct answer
      -1  → wrong answer (bubble filled but wrong)
       0  → unattempted (no bubble filled)

    Returns (total_score, detailed_results_dict)
    """
    score = 0
    detailed = {}

    for q_num, correct in answer_key.items():
        student = student_answers.get(q_num, "")

        if not student:
            mark = 0    # unattempted
        elif student.upper() == correct.upper():
            mark = 1    # correct
        else:
            mark = -1   # wrong

        score += mark
        detailed[q_num] = {
            "student_answer": student,
            "correct_answer": correct,
            "mark": mark
        }

    return score, detailed


# ─────────────────────────────────────────────────────────────────────────────
#  MAIN ANALYSIS PIPELINE
# ─────────────────────────────────────────────────────────────────────────────

def analyze_omr(image_path, answer_key_path=None, layout_path=None):
    """Full pipeline: image → register number + answers + score."""

    # ── Layout defaults ────────────────────────────────────────────────────
    layout = {
        "auto_detect":          True,
        "register_digits":      10,
        "total_questions":      100,
        "options_per_question": 4,
        "bubble_fill_threshold": 0.35,
        "min_bubble_area":      500,
        "max_bubble_area":      50000,
        "tolerance_y":          20,
        "tolerance_x":          12,
    }
    if layout_path and os.path.exists(layout_path):
        with open(layout_path, encoding="utf-8") as f:
            user_layout = json.load(f)
            layout.update({k: v for k, v in user_layout.items() if not k.startswith("_") and v is not None})

    # ── Load answer key ────────────────────────────────────────────────────
    answer_key = None
    if answer_key_path and os.path.exists(answer_key_path):
        with open(answer_key_path, encoding="utf-8") as f:
            answer_key = json.load(f)
            if len(answer_key) > 0:
                layout["total_questions"] = len(answer_key)
                sys.stderr.write(f"[PY] Detected {len(answer_key)} questions in answer key\n")

    # ── Load image ──────────────────────────────────────────────────────────
    image = cv2.imread(image_path)
    if image is None:
        raise FileNotFoundError(f"Cannot read image: {image_path}")

    h, w = image.shape[:2]
    sys.stderr.write(f"[PY] Image loaded: {w}x{h}\n")

    # ── Pre-process for sheet detection ─────────────────────────────────────
    gray, thresh = preprocess_image(image)
    
    # ── Perspective transform (warp sheet) ──────────────────────────────────
    sheet_contour = find_sheet_contour(thresh)
    if sheet_contour is not None:
        sys.stderr.write("[PY] OMR sheet contour detected, warping...\n")
        warped = perspective_transform(image, sheet_contour)
        gray, thresh = preprocess_image(warped)
        h, w = gray.shape[:2]
    else:
        sys.stderr.write("[PY] WARNING: OMR sheet contour NOT detected, using raw image\n")
        warped = image

    # ── Extract register number (Multiple Strategies) ────────────────────────
    # Strategy 1: Bubble-grid detection
    register_no = None
    try:
        register_no = extract_register_number_bubbles(gray, thresh, layout)
        if register_no:
            sys.stderr.write(f"[PY] Register number extracted via Bubbles: {register_no}\n")
    except Exception as e:
        sys.stderr.write(f"[PY] Bubble register extraction skipped: {e}\n")

    # Strategy 2: OCR Fallback (if bubble grid not found or user explicitly wants OCR)
    if not register_no or register_no == "UNKNOWN":
        reg_y2 = int(h * 0.35)
        reg_gray = gray[0:reg_y2, 0:w]
        try:
            register_no = extract_register_number_ocr(reg_gray)
            if register_no != "UNKNOWN":
                sys.stderr.write(f"[PY] Register number extracted via OCR: {register_no}\n")
        except Exception as e:
            sys.stderr.write(f"[PY] OCR register extraction error: {e}\n")
            register_no = "UNKNOWN"

    if not register_no:
        register_no = "UNKNOWN"

    sys.stderr.write(f"[PY] Final Register number: {register_no}\n")

    # ── Extract answers (from warped sheet) ────────────────────────────────
    try:
        student_answers = extract_answers(gray, thresh, layout)
    except Exception as e:
        sys.stderr.write(f"[PY] Answer extraction error: {e}\n")
        total_q = layout.get("total_questions", 100)
        student_answers = {str(i + 1): "" for i in range(int(total_q))}

    # ── Calculate score ─────────────────────────────────────────────────────
    score = 0
    detailed_results = {}
    if answer_key:
        score, detailed_results = calculate_score(student_answers, answer_key)
    else:
        for q, a in student_answers.items():
            detailed_results[q] = {"student_answer": a, "correct_answer": "", "mark": 0}

    total_questions = layout.get("total_questions", 100)
    total_attempted = sum(1 for a in student_answers.values() if a)
    total_correct   = sum(1 for v in detailed_results.values() if v.get("mark") ==  1)
    total_wrong     = sum(1 for v in detailed_results.values() if v.get("mark") == -1)
    unattempted     = total_questions - total_attempted

    return {
        "register_no":      register_no,
        "answers":          student_answers,
        "detailed_results": detailed_results,
        "score":            score,
        "total_questions":  total_questions,
        "total_attempted":  total_attempted,
        "total_correct":    total_correct,
        "total_wrong":      total_wrong,
        "unattempted":      unattempted,
    }


# ─────────────────────────────────────────────────────────────────────────────
#  CLI ENTRY POINT
# ─────────────────────────────────────────────────────────────────────────────

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="OMR Sheet Analyzer")
    parser.add_argument("image", help="Path to the OMR sheet image")
    parser.add_argument("--answer-key", dest="answer_key", help="Path to answer key JSON file")
    parser.add_argument("--layout", dest="layout", help="Path to layout JSON file")
    args = parser.parse_args()

    try:
        result = analyze_omr(args.image, args.answer_key, args.layout)
        print(json.dumps(result))
    except Exception as e:
        sys.stderr.write(f"[PY] Fatal error: {e}\n")
        error_result = {
            "register_no": "ERROR",
            "answers": {},
            "detailed_results": {},
            "score": 0,
            "total_questions": 0,
            "total_attempted": 0,
            "total_correct": 0,
            "total_wrong": 0,
            "unattempted": 0,
            "error": str(e)
        }
        print(json.dumps(error_result))
        sys.exit(1)
