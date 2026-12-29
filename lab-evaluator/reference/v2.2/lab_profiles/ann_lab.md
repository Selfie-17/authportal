# Artificial Neural Networks Lab (26DA1182, M.Tech)

## Course facts
- Programme: **M.Tech**. Expect postgraduate depth in D3 and D4: the student should justify design choices, analyse results (for example complexity, comparisons, error analysis) and connect them to theory. A correct implementation with only surface observations earns at most "good" in D3 and D4. Do not reward extra complexity that the manual does not ask for.
- Language: **MATLAB or Python**. Exp 5 explicitly requires a MATLAB script; "pattern net" in Exp 3 refers to MATLAB's patternnet. **[GUESS]** Python (NumPy, scikit-learn, Keras/PyTorch) is accepted for the other experiments unless the manual says MATLAB.
- Related theory: Artificial Intelligence and Neural Networks (26DAI1103): McCulloch-Pitts neuron, perceptron, linear separability, MLPs, gradient descent, learning laws, backpropagation, associative memory, Hopfield networks, self-organizing maps.
- Course outcomes: CO1 characteristics and types of ANN; CO2 perceptron learning and backpropagation; CO3 classification techniques; CO4 CNN design and classification; CO5 sequence learning with LSTM and GRU.

## Experiments (syllabus list; the manual given at run time wins if different)
| Id | Experiment | What must be shown | COs |
|---|---|---|---|
| Exp 1 | Perceptron | weights, bias, activation, perceptron learning rule, training loop | CO1, CO2 |
| Exp 2 | AND and OR gates with perceptron | both gates trained, truth tables reproduced | CO2 |
| Exp 3 | Crab classification using pattern net | dataset loaded, patternnet (or equivalent MLP), train/test, accuracy/confusion | CO3 |
| Exp 4 | Wine classification using backpropagation | multi-class MLP trained with backpropagation, evaluation | CO2, CO3 |
| Exp 5 | MATLAB script with four functions | addition, subtraction, multiplication, division as functions; division by zero handled | — |
| Exp 6 | Linearly separable data with perceptron | data generated/loaded, perceptron converges, decision boundary shown | CO2 |
| Exp 7 | LSTM for time series prediction | sequence windows, LSTM model, train/test in time order, error metric, plot | CO5 |
| Exp 8 | Analyse and evaluate CNN and RNN | a CNN and an RNN trained/evaluated and compared | CO4, CO5 |
| Exp 9 | Analyse ImageNet, GoogLeNet, ResNet CNNs | architectures compared (layers, parameters, accuracy), possibly via pretrained models | CO4 |
| Exp 10 | LSTM/GRU for stock price prediction | historical prices, scaling, windows, LSTM or GRU, prediction vs actual plot, error metric | CO5 |

## Correct implementation (D2 cues)
- Perceptron update w ← w + η(t − y)x applied per sample; bias updated; stops on convergence or epoch limit.
- MLP: output layer and loss suit the task (softmax + cross-entropy for multi-class wine).
- Data split into train/test (and validation where used); normalization fitted on training data.
- Time series: split in time order (no shuffling across the split); scaler fitted on training period; sliding windows built correctly.
- CNN/RNN comparison uses the same data and metric for both.
- Exp 9: if pretrained models are used, the record explains what was compared.

## Results and observations (D3 cues)
Weight/epoch tables for perceptron experiments; truth tables; confusion matrices and accuracy; loss/accuracy curves; prediction-vs-actual plots for LSTM/GRU with RMSE/MAE; a comparison table for Exp 8 and Exp 9.

## Concepts to look for (D4 cues)
Linear separability (and why XOR fails), learning rate, epochs, backpropagation and gradient descent, overfitting, convolution and pooling, vanishing gradients and why LSTM/GRU help, residual connections in ResNet.

## Organization (D5 cues)
Separate scripts/notebooks per experiment; seeds stated; plots labelled; hyperparameters listed in one place.

## Common mistakes to check
Perceptron updating only when correct, or never updating bias; shuffled time series split; scaler fitted on the full series; predicting on training data and calling it test; wrong loss for multi-class; claiming ImageNet is a network (it is a dataset; AlexNet is the network usually meant) **[GUESS]**; division by zero not handled in Exp 5.

## Do not penalize
MATLAB vs Python where the manual allows either; using a framework's built-in layers for CNN/LSTM; small models or few epochs due to hardware, if the results are discussed.

## Viva focus
Why their perceptron cannot learn XOR; what each weight update did in their table; why the time-series split must keep order; what makes LSTM better than a simple RNN in their results; what a residual connection does.
