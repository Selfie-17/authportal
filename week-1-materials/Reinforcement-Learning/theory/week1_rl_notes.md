# Week 1 Theory Notes: Introduction to Reinforcement Learning & Agent–Environment Framework

**Course:** Reinforcement Learning Laboratory (CSE E4 — Semester 2)  
**Department:** Computer Science and Engineering, RGUKT Nuzvid

---

## 1. Artificial Intelligence & Reinforcement Learning
Artificial Intelligence (AI) enables agents to perceive their environment and take actions to achieve goals. **Reinforcement Learning (RL)** is a paradigm of machine learning focused on **sequential decision-making under uncertainty**, where an agent learns optimal behavior through **trial-and-error interaction** with an environment rather than from labeled input–output pairs.

## 2. Supervised vs. Unsupervised vs. Reinforcement Learning

| Criterion | Supervised Learning | Unsupervised Learning | Reinforcement Learning |
|---|---|---|---|
| **Training Signal** | Labeled input–output pairs $(x, y)$ | Unlabeled data $x$ | Scalar reward signal $r_t$ (often delayed) |
| **Feedback Type** | Instructive (correct answer given) | No explicit feedback | Evaluative (how good the action was) |
| **Data Assumption** | Usually i.i.d. static dataset | Static dataset | Non-i.i.d.; actions alter future states |
| **Goal** | Minimize prediction error | Discover latent structure/clusters | Maximize expected cumulative return $G_t$ |

## 3. Agent–Environment Interaction Loop
At each discrete time step $t = 0, 1, 2, \dots$:
1. The **Agent** observes the current **State** $s_t \in \mathcal{S}$.
2. The agent selects an **Action** $a_t \in \mathcal{A}(s_t)$ using its policy $\pi$.
3. The **Environment** transitions to a new state $s_{t+1} \in \mathcal{S}$ and emits a scalar **Reward** $r_t \in \mathbb{R}$.

## 4. Markov Decision Process (MDP)
An MDP is formally defined as a 5-tuple $(\mathcal{S}, \mathcal{A}, P, R, \gamma)$:
- $\mathcal{S}$: Finite set of states.
- $\mathcal{A}$: Finite set of actions.
- $P(s' \mid s, a) = \Pr(S_{t+1}=s' \mid S_t=s, A_t=a)$: State transition probability satisfying the **Markov property** (the future depends only on the current state and action, not prior history).
- $R(s, a, s')$: Reward function.
- $\gamma \in [0, 1)$: **Discount factor** weighting future rewards relative to immediate rewards.

## 5. Cumulative Reward & Discount Factor
The **Return** $G_t$ from time step $t$ is the discounted sum of future rewards:
$$G_t = \sum_{k=0}^{\infty} \gamma^k R_{t+k+1} = R_{t+1} + \gamma G_{t+1}$$
- $\gamma = 0$: Myopic agent (optimizes only immediate reward).
- $\gamma \to 1$: Far-sighted agent (values long-term rewards strongly).

## 6. Policy & Value Functions
- **Policy ($\pi$)**: A mapping from states to actions: deterministic $a = \pi(s)$ or stochastic $\pi(a \mid s) = \Pr(A_t=a \mid S_t=s)$.
- **State-Value Function ($V^\pi(s)$)**: Expected return starting from state $s$ and following $\pi$:
  $$V^\pi(s) = \mathbb{E}_\pi [G_t \mid S_t = s]$$
- **Action-Value Function ($Q^\pi(s, a)$)**: Expected return starting from $s$, taking action $a$, and thereafter following $\pi$:
  $$Q^\pi(s, a) = \mathbb{E}_\pi [G_t \mid S_t = s, A_t = a]$$

## 7. Exploration vs. Exploitation
- **Exploitation**: Choosing the action with the highest current estimated value $\arg\max_a Q(s, a)$.
- **Exploration**: Trying non-greedy actions to discover potentially higher-reward paths.
- **$\epsilon$-greedy Strategy**: With probability $1 - \epsilon$ choose the greedy action; with probability $\epsilon$ choose a uniformly random action. Decaying $\epsilon$ over episodes transitions from exploration to exploitation.

## 8. Tabular Q-Learning
Q-Learning is an **off-policy, model-free** Temporal-Difference (TD) control algorithm that directly approximates the optimal action-value function $Q^*(s, a)$:
$$Q(s_t, a_t) \leftarrow Q(s_t, a_t) + \alpha \Big[ r_t + \gamma \max_{a'} Q(s_{t+1}, a') - Q(s_t, a_t) \Big]$$
where $\alpha \in (0, 1]$ is the learning rate and $\delta_t = r_t + \gamma \max_{a'} Q(s_{t+1}, a') - Q(s_t, a_t)$ is the **TD error**. Once converged, the greedy policy is $\pi^*(s) = \arg\max_a Q(s, a)$.
