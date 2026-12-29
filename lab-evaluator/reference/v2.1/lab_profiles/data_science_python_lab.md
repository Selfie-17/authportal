# Data Science using Python Lab (23CS2282)

## Course facts
- Programme: **B.Tech**. Expect undergraduate depth: a correct, working implementation with clear observations can earn full marks. Do not expect research-level analysis.
- Language: **Python** in Jupyter notebooks; NumPy, pandas, Matplotlib, Seaborn, scikit-learn.
- Lab assessment (internal 40%): Experiments 25%, Report/Viva/Quiz/MCQ/Lab project 15%.
- Each experiment is large and has sub-parts; treat each sub-part as a requirement.

## Experiments (syllabus list; the manual given at run time wins if different)
| Id | Experiment | Required parts |
|---|---|---|
| Exp 1 | Python foundations | a) basics: first program, types, expressions, variables, string operations; b) lists, tuples, sets, dictionaries; c) conditions, loops, functions, objects and classes; d) reading/writing files with open, loading/working/saving data with pandas; e) NumPy 1-D and 2-D arrays |
| Exp 2 | Data analysis workflow | a) importing datasets, understanding domain and dataset, basic insights; b) cleaning: missing values, formatting, normalization, binning, indicator variables; c) model development: simple and multiple linear regression, evaluation by visualization, polynomial regression and pipelines, R² and MSE in-sample, prediction and decision making; d) summarizing: descriptive statistics, grouping, ANOVA, correlation; e) model evaluation: over/under-fitting, model selection, ridge regression, grid search, refinement |
| Exp 3 | Visualization | a) Matplotlib basics, line plots (Immigration to Canada dataset); b) area plots, histograms, bar charts; c) pie charts, box plots, scatter plots, bubble plots; d) waffle charts, word clouds, Seaborn and regression plots |
| Exp 4 | Machine learning | a) applications, supervised vs unsupervised, ML libraries; b) linear and non-linear regression, evaluation; c) classification: KNN, decision trees, logistic regression, SVM, evaluation; d) clustering: k-means, hierarchical, density-based (DBSCAN) |

## Correct implementation (D2 cues)
- pandas operations give the asked result; cleaning is actually applied (assigned back), not only displayed.
- Normalization, encoding and imputation fitted on training data only once a train/test split exists.
- Regression: R² and MSE computed on the right set; polynomial features via PolynomialFeatures/Pipeline when asked.
- Ridge and grid search: alpha range searched with cross-validation, best parameters reported.
- Classification metrics suit the task (accuracy, confusion matrix, F1, Jaccard/log loss where asked).
- Clustering: features scaled for k-means/DBSCAN; k or eps chosen with some justification (elbow, silhouette, k-distance).
- Plots are the requested type and use the requested dataset.

## Results and observations (D3 cues)
Saved outputs: DataFrame heads/describe, metric values, plots with titles, axis labels and legends. Observations should interpret: what correlation/ANOVA says, which model is better and why, signs of over/under-fitting, what the clusters mean.

## Concepts to look for (D4 cues)
Missing-value strategies, normalization vs standardization, correlation vs causation, p-value in ANOVA, bias-variance, regularization, train/test split and cross-validation, supervised vs unsupervised.

## Organization (D5 cues)
Notebook sections follow Exp/sub-part numbering (e.g. "2(b) Cleaning"), cells in run order, outputs kept, no huge raw printouts.

## Common mistakes to check
Cleaning results not assigned back; scaling before the split; R² reported on training data only; ANOVA without reading the p-value; grid search with no cross-validation; clustering unscaled data; plots without labels; cells executed out of order (execution counts); word cloud missing stopword handling when asked.

## Do not penalize
Plotly or other plotting libraries when the plot type is right (unless the manual requires Matplotlib); different datasets where the manual allows a choice; different but valid hyperparameter ranges.

## Viva focus
Why they chose a missing-value strategy; what their R² and MSE mean; how they would spot overfitting in their own results; why scaling matters for k-means and KNN.
