# imports & helper classes
import os
import cv2
import numpy as np
import tkinter as tk
from PIL import Image, ImageTk
from mediapipe.python.solutions.pose import Pose, PoseLandmark, POSE_CONNECTIONS
from mediapipe.python.solutions.drawing_utils import draw_landmarks
import math

# === Angle calculation functions
def calculate_angle(a, b, c):
    """Calculate angle between three points a, b, c where b is the vertex"""
    a = np.array([a.x, a.y])
    b = np.array([b.x, b.y])
    c = np.array([c.x, c.y])
    
    radians = np.arctan2(c[1] - b[1], c[0] - b[0]) - np.arctan2(a[1] - b[1], a[0] - b[0])
    angle = np.abs(radians * 180.0 / np.pi)
    
    if angle > 180.0:
        angle = 360 - angle
    
    return angle

def get_joint_angles(pose_landmarks):
    """Calculate key joint angles from pose landmarks"""
    lm = pose_landmarks.landmark
    
    angles = {}
    
    # 肩部角度 (左肩-左肘-左腕)
    if (lm[PoseLandmark.LEFT_SHOULDER.value].visibility > 0.5 and 
        lm[PoseLandmark.LEFT_ELBOW.value].visibility > 0.5 and 
        lm[PoseLandmark.LEFT_WRIST.value].visibility > 0.5):
        angles['left_shoulder'] = calculate_angle(
            lm[PoseLandmark.LEFT_SHOULDER.value],
            lm[PoseLandmark.LEFT_ELBOW.value],
            lm[PoseLandmark.LEFT_WRIST.value]
        )
    
    # 右肩部角度 (右肩-右肘-右腕)
    if (lm[PoseLandmark.RIGHT_SHOULDER.value].visibility > 0.5 and 
        lm[PoseLandmark.RIGHT_ELBOW.value].visibility > 0.5 and 
        lm[PoseLandmark.RIGHT_WRIST.value].visibility > 0.5):
        angles['right_shoulder'] = calculate_angle(
            lm[PoseLandmark.RIGHT_SHOULDER.value],
            lm[PoseLandmark.RIGHT_ELBOW.value],
            lm[PoseLandmark.RIGHT_WRIST.value]
        )
    
    # 左肘部角度 (左肩-左肘-左腕)
    if (lm[PoseLandmark.LEFT_SHOULDER.value].visibility > 0.5 and 
        lm[PoseLandmark.LEFT_ELBOW.value].visibility > 0.5 and 
        lm[PoseLandmark.LEFT_WRIST.value].visibility > 0.5):
        angles['left_elbow'] = calculate_angle(
            lm[PoseLandmark.LEFT_SHOULDER.value],
            lm[PoseLandmark.LEFT_ELBOW.value],
            lm[PoseLandmark.LEFT_WRIST.value]
        )
    
    # 右肘部角度 (右肩-右肘-右腕)
    if (lm[PoseLandmark.RIGHT_SHOULDER.value].visibility > 0.5 and 
        lm[PoseLandmark.RIGHT_ELBOW.value].visibility > 0.5 and 
        lm[PoseLandmark.RIGHT_WRIST.value].visibility > 0.5):
        angles['right_elbow'] = calculate_angle(
            lm[PoseLandmark.RIGHT_SHOULDER.value],
            lm[PoseLandmark.RIGHT_ELBOW.value],
            lm[PoseLandmark.RIGHT_WRIST.value]
        )
    
    # 左髋部角度 (左肩-左髋-左膝)
    if (lm[PoseLandmark.LEFT_SHOULDER.value].visibility > 0.5 and 
        lm[PoseLandmark.LEFT_HIP.value].visibility > 0.5 and 
        lm[PoseLandmark.LEFT_KNEE.value].visibility > 0.5):
        angles['left_hip'] = calculate_angle(
            lm[PoseLandmark.LEFT_SHOULDER.value],
            lm[PoseLandmark.LEFT_HIP.value],
            lm[PoseLandmark.LEFT_KNEE.value]
        )
    
    # 右髋部角度 (右肩-右髋-右膝)
    if (lm[PoseLandmark.RIGHT_SHOULDER.value].visibility > 0.5 and 
        lm[PoseLandmark.RIGHT_HIP.value].visibility > 0.5 and 
        lm[PoseLandmark.RIGHT_KNEE.value].visibility > 0.5):
        angles['right_hip'] = calculate_angle(
            lm[PoseLandmark.RIGHT_SHOULDER.value],
            lm[PoseLandmark.RIGHT_HIP.value],
            lm[PoseLandmark.RIGHT_KNEE.value]
        )
    
    # 躯干角度 (左肩-左髋-左膝)
    if (lm[PoseLandmark.LEFT_SHOULDER.value].visibility > 0.5 and 
        lm[PoseLandmark.LEFT_HIP.value].visibility > 0.5 and 
        lm[PoseLandmark.LEFT_KNEE.value].visibility > 0.5):
        angles['torso'] = calculate_angle(
            lm[PoseLandmark.LEFT_SHOULDER.value],
            lm[PoseLandmark.LEFT_HIP.value],
            lm[PoseLandmark.LEFT_KNEE.value]
        )
    
    # 头部角度 (左耳-鼻子-右耳)
    if (lm[PoseLandmark.LEFT_EAR.value].visibility > 0.5 and 
        lm[PoseLandmark.NOSE.value].visibility > 0.5 and 
        lm[PoseLandmark.RIGHT_EAR.value].visibility > 0.5):
        angles['head'] = calculate_angle(
            lm[PoseLandmark.LEFT_EAR.value],
            lm[PoseLandmark.NOSE.value],
            lm[PoseLandmark.RIGHT_EAR.value]
        )
    
    return angles

# === Embedding
class PoseEmbedder:
    def __call__(self, pose_landmarks):
        lm = pose_landmarks.landmark
        coords = np.array([[p.x, p.y, p.z] for p in lm])
        center = (coords[PoseLandmark.LEFT_HIP.value] + coords[PoseLandmark.RIGHT_HIP.value]) / 2
        coords -= center
        d = np.linalg.norm(coords[PoseLandmark.LEFT_SHOULDER.value] - coords[PoseLandmark.RIGHT_SHOULDER.value])
        coords /= d
        return coords.flatten()

# === KNN classifier
class PoseClassifier:
    def __init__(self, samples_folder: str, k: int = 5):
        self.k = k
        self.samples = []
        for fname in os.listdir(samples_folder):
            if not fname.endswith('.csv'): continue
            cls = fname[:-4]
            data = np.loadtxt(os.path.join(samples_folder, fname), delimiter=',')
            if data.ndim == 1:
                data = data[np.newaxis, :]
            for row in data:
                self.samples.append((cls, row))
        assert self.samples, f"No CSV found in {samples_folder}"

    def predict(self, emb: np.ndarray) -> dict:
        dists = [(cls, np.linalg.norm(row - emb)) for cls, row in self.samples]
        dists.sort(key=lambda x: x[1])
        topk = dists[:self.k]
        votes = {}
        for cls, _ in topk:
            votes[cls] = votes.get(cls, 0) + 1
        return votes

# === Sit-up cycle logic: 0-45-90-45-0
class SitupCycleCounter:
    def __init__(self):
        self.count = 0
        self.seq = []
        self.error_message = None
        self.pattern = ['standard_0', 'standard_45', 'standard_90', 'standard_45', 'standard_0']

    def update(self, pose_label):
        # 只采信标准动作
        if pose_label.startswith('standard_'):
            # 如果当前序列长度小于pattern，且下一个动作与pattern对应位置一致，则加入
            idx = len(self.seq)
            if idx < len(self.pattern) and pose_label == self.pattern[idx]:
                self.seq.append(pose_label)
            # 如果动作与pattern不一致，重置序列（只允许严格顺序）
            elif idx == 0 and pose_label == self.pattern[0]:
                self.seq = [pose_label]
            elif idx > 0 and pose_label == self.pattern[0]:
                # 允许在任意时刻重新开始
                self.seq = [pose_label]
            # 其它情况忽略

        # 检查是否完成一个完整周期
        if self.seq == self.pattern:
            # 统计当前周期中各个动作的出现次数
            standard0_count = self.seq.count('standard_0')
            standard45_count = self.seq.count('standard_45')
            standard90_count = self.seq.count('standard_90')
            
            # 根据次数判断缺少哪些动作
            missing_actions = []
            if standard0_count < 2:
                missing_actions.append('shoulder/hip')
            if standard45_count < 2:
                missing_actions.append('head')
            if standard90_count < 1:
                missing_actions.append('elbow')
            
            if missing_actions:
                self.error_message = 'lack: ' + ', '.join(missing_actions)
                # 有错误时不增加计数
            else:
                self.error_message = None
                # 没有错误时才增加计数
                self.count += 1
            self.seq = []
        else:
            # 在周期进行中，不显示错误信息
            self.error_message = None
        return self.count, self.error_message

# === Setup
video_path = 'videos/21.mp4'
classifier = PoseClassifier('fitness_poses_csvs_out', k=5)
embedder = PoseEmbedder()
pose_ui = Pose(static_image_mode=False, min_detection_confidence=0.5)
cycle_counter = SitupCycleCounter()

cap = cv2.VideoCapture(video_path)
fps = int(cap.get(cv2.CAP_PROP_FPS)) or 30

# UI
root = tk.Tk()
root.title('仰卧起坐识别与计数')
label = tk.Label(root)
label.pack()
last_pose = "don't know"

def update_ui():
    global last_pose
    ret, frame = cap.read()
    if not ret:
        cap.release(); root.destroy(); return

    res = pose_ui.process(cv2.cvtColor(frame, cv2.COLOR_BGR2RGB))
    raw_label = "don't know"
    angles = {}
    
    if res.pose_landmarks:
        emb = embedder(res.pose_landmarks)
        votes = classifier.predict(emb)
        print("votes:", votes)
        draw_landmarks(frame, res.pose_landmarks, POSE_CONNECTIONS)
        
        # 计算关节角度
        angles = get_joint_angles(res.pose_landmarks)
        
        if votes:
            raw_label = max(votes, key=votes.get)
        else:
            raw_label = "don't know"
    else:
        raw_label = "don't know"

    count, error = cycle_counter.update(raw_label)

    # 显示当前动作（只显示标准动作）
    display_pose = last_pose
    if raw_label.startswith('standard_'):
        display_pose = raw_label
        last_pose = raw_label

    # 文本输出
    cv2.putText(frame, f"Count: {count}", (10, 40), cv2.FONT_HERSHEY_SIMPLEX, 1, (0,255,0), 2)
    cv2.putText(frame, f"Pose: {display_pose}", (10, 80), cv2.FONT_HERSHEY_SIMPLEX, 0.9, (255,255,0), 2)
    if error:
        cv2.putText(frame, error, (10, 120), cv2.FONT_HERSHEY_SIMPLEX, 1, (0,0,255), 2)

    # 显示关节角度
    y_offset = 160
    for joint, angle in angles.items():
        if angle is not None:
            cv2.putText(frame, f"{joint}: {angle:.1f}°", (10, y_offset), 
                       cv2.FONT_HERSHEY_SIMPLEX, 0.6, (255,255,255), 2)
            y_offset += 30
    
    # 在控制台输出角度信息
    if angles:
        print("=== Joint Angles ===")
        for joint, angle in angles.items():
            if angle is not None:
                print(f"{joint}: {angle:.1f}°")
        print("==================")

    img = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
    img = ImageTk.PhotoImage(image=Image.fromarray(img))
    label.imgtk = img
    label.configure(image=img)
    root.after(int(1000 / fps), update_ui)

root.after(0, update_ui)
root.mainloop()

