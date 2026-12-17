# Week 1: Introduction to Reinforcement Learning and the Agent–Environment Framework

**Course:** Reinforcement Learning Laboratory (RL Lab)  
**Target:** CSE E4 (Sections 3 & 6) — AY 2026–2027, Semester 2  
**Faculty:** HOD CSE (`hod.cse@rguktn.ac.in`)

---

## Directory Contents

- `Week_1_Reinforcement_Learning_Lab_Manual.pdf` — Complete Week 1 lab manual (theory, MDP math, Q-Learning algorithm, code walkthroughs, sample outputs, viva questions, and exercises).
- `theory/week1_rl_notes.md` — Concise theory reference covering RL vs. SL/UL, MDPs, returns, value functions, $\epsilon$-greedy exploration, and Q-Learning.
- `source/`
  - `01_agent_environment.py` — 1D corridor agent–environment feedback loop with $\epsilon$-greedy action selection and discounted return calculation.
  - `02_gridworld_env.py` — 4×4 Gridworld MDP environment with start, goal, hazard, wall cells, and ASCII rendering.
  - `03_q_learning_gridworld.py` — Tabular Q-Learning trainer over 400 episodes displaying `V(s)` and derived greedy policy $\pi^*(s)$.
- `sample_outputs/` — Verified execution logs for all three Python scripts.
- `exercises/week1_exercises.md` — Practice exercises for Week 1 lab submission.

---

## Prerequisites & Execution

- **Python:** Python 3.10+ (all provided scripts use only the Python standard library; `numpy` and `matplotlib` are optional if you extend them with plots).

Run the scripts from the `Reinforcement-Learning/` directory:

```bash
python3 source/01_agent_environment.py
python3 source/02_gridworld_env.py
python3 source/03_q_learning_gridworld.py
```

## Submission Instructions

1. Read `Week_1_Reinforcement_Learning_Lab_Manual.pdf`.
2. Execute all three Python programs and verify your outputs against `sample_outputs/`.
3. Complete the exercises in `exercises/week1_exercises.md`.
4. Compile your Python code, execution outputs, observations, and exercise answers into a **`.pdf` lab report** and submit it through the Student Academics portal.
